package com.huangguo.drama.ui.agent

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentApprovalRequest
import com.huangguo.drama.agent.AgentChatMessage
import com.huangguo.drama.agent.AgentMessageRole
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.ui.comic.ComicThumbnail
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.ui.comic.ComicBibleSheet
import com.huangguo.drama.ui.comic.ComicChatResultCard
import com.huangguo.drama.ui.comic.ComicCreationDialog
import com.huangguo.drama.ui.comic.ComicLibraryData
import com.huangguo.drama.ui.comic.ComicCreationRequest
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.ui.comic.parseComicCardSummaryFromToolPayload
import com.huangguo.drama.ui.comic.ComicReaderScreen
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.launch
import com.huangguo.drama.agent.AgentSessionSummary
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class DirectorDrafts {
    private val values = androidx.compose.runtime.mutableStateMapOf<Pair<String, String>, String>()
    private val recent = linkedSetOf<Pair<String, String>>()

    operator fun get(key: Pair<String, String>) = values[key].orEmpty()

    operator fun set(key: Pair<String, String>, value: String) {
        recent.remove(key)
        if (value.isEmpty()) values.remove(key) else {
            values[key] = value
            recent.add(key)
        }
    }

    // Keep whole drafts, newest first, within a bounded Activity saved-state budget.
    internal fun snapshot(): List<String> = buildList {
        var remaining = 64 * 1024
        for (key in recent.toList().asReversed()) {
            val text = this@DirectorDrafts[key]
            val size = key.first.length + key.second.length + text.length + 24
            if (size > remaining) continue
            remaining -= size
            add(key.first)
            add(key.second)
            add(text)
        }
    }

    companion object {
        fun restore(saved: List<String>) = DirectorDrafts().apply {
            saved.chunked(3).asReversed().forEach { (project, session, text) -> this[project to session] = text }
        }
        val saver = listSaver<DirectorDrafts, String>(save = { it.snapshot() }, restore = { restore(it) })
    }
}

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

@Composable
private fun WarmPaperOptionItem(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 12.sp
        )
    }
}

@Composable
private fun WarmPaperSandChip(
    label: String,
    accentText: Boolean = false,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = if (accentText) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
        fontSize = 12.5.sp,
        fontWeight = if (accentText) FontWeight.Bold else FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SandContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun WarmPaperLiveRunCard(
    title: String,
    badge: String,
    canStop: Boolean,
    onStop: () -> Unit,
    onClick: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = badge,
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SandContainer)
                    .padding(horizontal = 9.dp, vertical = 3.dp)
            )
            if (canStop) {
                Text(
                    text = "停止",
                    color = HuangguoColors.CrimsonHot,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.ErrorSoftBg)
                        .clickable(onClick = onStop)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                )
            }
        }
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(999.dp)),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
        )
    }
}

@Composable
private fun AgentDirectorTopBar(
    title: String,
    onOpenDrawer: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 圆形暖沙抽屉按钮 ☰
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(HuangguoColors.SandContainer)
                .clickable(onClick = onOpenDrawer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Menu,
                contentDescription = "打开会话历史",
                tint = HuangguoColors.TextPrimary,
                modifier = Modifier.size(19.dp)
            )
        }

        // 可点击书卷标题（点击打开抽屉）
        Text(
            text = "$title ▾",
            color = HuangguoColors.TextPrimary,
            fontSize = 18.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onOpenDrawer)
                .padding(horizontal = 4.dp, vertical = 4.dp)
        )

        TopBarActionPill(label = "设定集", onClick = onOpenBible)
        TopBarActionPill(label = "设置", onClick = onOpenSettings)
    }
}

@Composable
private fun TopBarActionPill(
    label: String,
    onClick: () -> Unit
) {
    Text(
        text = label,
        color = HuangguoColors.TextPrimary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SandContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}

@Composable
private fun AgentEmptyWelcomeHero(
    readySlotCount: Int,
    isDirectorReady: Boolean,
    onImportNovelFile: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onOpenModelSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val totalSlots = AgentModelSlot.entries.size

    fun runOrGuideToModelSettings(action: () -> Unit) {
        if (isDirectorReady) {
            action()
        } else {
            Toast.makeText(context, "请先配置总导演 API Key，再开始制作", Toast.LENGTH_SHORT).show()
            onOpenModelSettings()
        }
    }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(HuangguoColors.MangoGradient),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HuangguoIcons.MovieCreation,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(28.dp)
            )
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "长篇小说 AI 影视总导演",
                color = HuangguoColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Text(
                text = "严格忠实原著情节与对白 · 6 模型专家协同编排 · 定妆照与预算上限双闸门审批，其余工序全自动连续出片",
                color = HuangguoColors.TextSecondary,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 360.dp)
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WelcomeBadge("原著忠实校验")
            WelcomeBadge("6 槽位协同")
            WelcomeBadge("定妆 & 预算双闸门")
        }

        if (!isDirectorReady) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.WarningSoftBg)
                    .border(
                        1.dp,
                        HuangguoColors.FlameOrange.copy(alpha = 0.45f),
                        RoundedCornerShape(14.dp)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = HuangguoColors.FlameOrange,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "尚未配置总导演模型密钥",
                        color = HuangguoColors.WarningInk,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = "首次使用请先填写总控导演模型的 API Key（支持 Gemini / OpenAI 兼容 / Claude），配置完成后即可一键导入小说自动出片。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
                Button(
                    onClick = onOpenModelSettings,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.FlameOrange,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = HuangguoIcons.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "先配置总导演 API Key",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            QuickStartPromptCard(
                icon = Icons.Rounded.Add,
                title = "导入小说 TXT / EPUB",
                subtitle = if (isDirectorReady) {
                    "自动切分章节并建立全书角色、场景与剧情设定集"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = isDirectorReady,
                onClick = { runOrGuideToModelSettings(onImportNovelFile) }
            )
            QuickStartPromptCard(
                icon = HuangguoIcons.AutoAwesome,
                title = "严格按原著制作第 1–3 章",
                subtitle = if (isDirectorReady) {
                    "自动完成剧本改编、角色定妆确认、分镜视频渲染与合片"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = false,
                onClick = { runOrGuideToModelSettings { onQuickPrompt("严格按原著制作第 1–3 章") } }
            )
            QuickStartPromptCard(
                icon = Icons.Rounded.Person,
                title = "先提取全书角色并出定妆照",
                subtitle = if (isDirectorReady) {
                    "先锁定主要角色外貌、服饰与声线，再批量启动章节制作"
                } else {
                    "需先配置总导演 API Key · 点击前往配置"
                },
                accent = false,
                onClick = { runOrGuideToModelSettings { onQuickPrompt("先提取全书角色并出定妆照") } }
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(if (isDirectorReady) HuangguoColors.SurfaceCard else HuangguoColors.WarningSoftBg)
                .border(
                    1.dp,
                    if (isDirectorReady) HuangguoColors.BorderSubtle else HuangguoColors.FlameOrange.copy(alpha = 0.4f),
                    RoundedCornerShape(12.dp)
                )
                .clickable(onClick = onOpenModelSettings)
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = HuangguoIcons.Tune,
                contentDescription = null,
                tint = if (isDirectorReady) HuangguoColors.MangoGold else HuangguoColors.FlameOrange,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "已就绪 $readySlotCount / $totalSlots 个专家模型槽位",
                    color = if (isDirectorReady) HuangguoColors.TextPrimary else HuangguoColors.WarningInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "点击管理模型库、密钥状态、并发限速与审批策略",
                    color = if (isDirectorReady) HuangguoColors.TextMuted else HuangguoColors.WarningInk.copy(alpha = 0.85f),
                    fontSize = 11.5.sp
                )
            }
            Text(
                text = "配置",
                color = if (isDirectorReady) HuangguoColors.MangoGold else HuangguoColors.FlameOrange,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun WelcomeBadge(text: String) {
    Text(
        text = text,
        color = HuangguoColors.MangoGold,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.22f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

@Composable
private fun QuickStartPromptCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (accent) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (accent) HuangguoColors.MangoGold.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (accent) HuangguoColors.MangoGold else HuangguoColors.InsetSurface),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (accent) Color.White else HuangguoColors.MangoGold,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun UserMessageBubble(message: AgentChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 308.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(HuangguoColors.UserBubbleBg)
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Text(
                text = message.content,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.5.sp,
                lineHeight = 21.sp
            )
        }
    }
}

@Composable
private fun SystemNoticePill(content: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = content,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(HuangguoColors.SurfaceElevated)
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun DirectorMessageCard(
    message: AgentChatMessage,
    onPlayVideo: (String) -> Unit,
    onExportVideo: (String) -> Unit,
    onInspectTool: (AgentToolInvocation) -> Unit = {},
    onOpenComicReader: (chapterId: String) -> Unit = {},
    liveChapters: List<ComicChapterSummary>,
    onOpenComicPanel: (ComicThumbnail) -> Unit,
    onExportComicPdf: (chapterId: String) -> Unit = {},
    onShareComic: ((chapterId: String, paths: List<String>) -> Unit)? = null,
    onConvertComicToMotion: ((chapterId: String) -> Unit)? = null
) {
    var thinkingExpanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val formattedContent = remember(message.content) { formatCleanProse(message.content) }
    val timeLabel = remember(message.createdAtMs) {
        runCatching {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(message.createdAtMs))
        }.getOrDefault("")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Card header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(HuangguoColors.MangoGradient),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HuangguoIcons.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = "AI 影视总导演",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (timeLabel.isNotBlank()) {
                Text(
                    text = timeLabel,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }

        // Collapsible Director Thinking section
        if (message.reasoningContent.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { thinkingExpanded = !thinkingExpanded }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "导演思考",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (thinkingExpanded) {
                            Icons.Rounded.KeyboardArrowUp
                        } else {
                            Icons.Rounded.KeyboardArrowDown
                        },
                        contentDescription = if (thinkingExpanded) "收起思考" else "展开思考",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (thinkingExpanded) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text(
                        text = message.reasoningContent.trim(),
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        // Prose content
        if (message.content.isNotBlank()) {
            Text(
                text = formattedContent,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                lineHeight = 21.sp
            )
        }

        // Inline Tool Execution Cards
        if (message.toolInvocations.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message.toolInvocations.forEach { invocation ->
                    InlineToolInvocationCard(
                        invocation = invocation,
                        onOpenDetail = { onInspectTool(invocation) }
                    )
                }
            }
        }

        // Inline Video Preview Card (from message or latest tool invocation)
        val videoPath = message.previewVideoPath
            ?.takeIf { it.isNotBlank() }
            ?: message.toolInvocations.lastOrNull { !it.previewVideoPath.isNullOrBlank() }?.previewVideoPath
        if (!videoPath.isNullOrBlank()) {
            InlineVideoPreviewCard(
                videoPath = videoPath,
                onPlayVideo = { onPlayVideo(videoPath) },
                onExportVideo = { onExportVideo(videoPath) }
            )
        }

        // Inline Comic Result Preview Card (from latest succeeded comic tool invocation)
        val comicCardModel = remember(message.toolInvocations) {
            message.toolInvocations
                .asReversed()
                .firstNotNullOfOrNull { inv ->
                    if (inv.status == ToolCallStatus.SUCCEEDED) {
                        parseComicCardSummaryFromToolPayload(
                            toolName = inv.toolName,
                            payloadJson = inv.payloadJson,
                            artifactPaths = inv.artifactPaths
                        )
                    } else {
                        null
                    }
                }
        }
        if (comicCardModel != null && comicCardModel.isAvailable(liveChapters)) {
            ComicChatResultCard(
                model = comicCardModel,
                onOpenReader = onOpenComicReader,
                onOpenPanel = onOpenComicPanel,
                onExportPdf = onExportComicPdf,
                onShareComic = onShareComic,
                onConvertToMotionComic = onConvertComicToMotion
            )
        }
    }
}

@Composable
private fun InlineToolInvocationCard(
    invocation: AgentToolInvocation,
    onOpenDetail: () -> Unit = {}
) {
    var expanded by rememberSaveable(invocation.id) { mutableStateOf(false) }
    val hasExpandableDetails = invocation.summary.isNotBlank() || invocation.artifactPaths.isNotEmpty()
    val elapsedText = remember(invocation.startedAtMs, invocation.finishedAtMs) {
        formatToolElapsed(invocation.startedAtMs, invocation.finishedAtMs)
    }

    val (badgeBg, badgeFg, badgeLabel) = when (invocation.status) {
        ToolCallStatus.PENDING -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextMuted, "排队中")
        ToolCallStatus.RUNNING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "执行中")
        ToolCallStatus.SUCCEEDED -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已完成")
        ToolCallStatus.FAILED -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "失败")
        ToolCallStatus.WAITING_APPROVAL -> Triple(HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk, "待确认")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenDetail() }
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (invocation.status) {
                ToolCallStatus.RUNNING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = HuangguoColors.MangoGold
                    )
                }

                ToolCallStatus.SUCCEEDED -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = HuangguoColors.EmeraldDone,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.FAILED -> {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = HuangguoColors.CrimsonHot,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.WAITING_APPROVAL -> {
                    Icon(
                        imageVector = HuangguoIcons.Pause,
                        contentDescription = null,
                        tint = HuangguoColors.FlameOrange,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.PENDING -> {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(HuangguoColors.TextMuted)
                    )
                }
            }

            Text(
                text = invocation.displayTitle.ifBlank { invocation.toolName },
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (elapsedText.isNotBlank()) {
                Text(
                    text = elapsedText,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }

            Text(
                text = badgeLabel,
                color = badgeFg,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )

            if (hasExpandableDetails) {
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "收起摘要" else "展开摘要",
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable { expanded = !expanded }
                        .padding(2.dp)
                )
            }
        }

        if (expanded && hasExpandableDetails) {
            HorizontalDivider(color = HuangguoColors.BorderSubtle)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (invocation.summary.isNotBlank()) {
                    Text(
                        text = invocation.summary,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                if (invocation.artifactPaths.isNotEmpty()) {
                    Text(
                        text = "已产出 ${invocation.artifactPaths.size} 项媒体资产",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentApprovalCard(
    approval: AgentApprovalRequest,
    sessionState: AgentSessionState,
    isSubmittingApproval: Boolean,
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onUpdatePolicyAndRespondApproval: (
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String
    ) -> Unit
) {
    var feedbackText by rememberSaveable(approval.id) { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.WarningSoftBg)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = approval.title.ifBlank { "导演节点确认" },
                color = HuangguoColors.WarningInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = if (isSubmittingApproval) "提交中…" else "待确认",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (approval.description.isNotBlank()) {
                Text(
                    text = approval.description,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp
                )
            }

            // Portrait preview strip for CHARACTER_PORTRAITS
            if (approval.kind == ApprovalKind.CHARACTER_PORTRAITS) {
                if (approval.previewPaths.isNotEmpty()) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(
                            items = approval.previewPaths,
                            key = { idx, path -> "${idx}_$path" }
                        ) { _, path ->
                            val imageModel = remember(path) { resolveAgentImageModel(path) }
                            var loadFailed by remember(path) { mutableStateOf(false) }
                            Box(
                                modifier = Modifier
                                    .width(102.dp)
                                    .height(134.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (imageModel != null && !loadFailed) {
                                    AsyncImage(
                                        model = imageModel,
                                        contentDescription = "角色定妆预览",
                                        contentScale = ContentScale.Crop,
                                        onError = { loadFailed = true },
                                        onSuccess = { loadFailed = false },
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Person,
                                            contentDescription = null,
                                            tint = HuangguoColors.TextMuted,
                                            modifier = Modifier.size(24.dp)
                                        )
                                        Text(
                                            text = if (loadFailed) "预览加载失败" else "暂无预览",
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.5.sp,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Person,
                            contentDescription = null,
                            tint = HuangguoColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "暂未返回角色定妆预览图，可前往顶部「设定集」查看角色资产或点击下方「重绘」。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            // Budget bar for BUDGET_LIMIT
            if (approval.kind == ApprovalKind.BUDGET_LIMIT) {
                // Show the trigger snapshot rather than substituting a later policy or session total.
                val request = approval.sanitized()
                val cap = request.budgetCapCny
                val spent = request.currentSpentCny

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "审批计入 ¥${String.format(Locale.US, "%.2f", spent)}",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (cap > 0.0) String.format(Locale.US, "项目审批阈值 ¥%.2f", cap) else "每次付费前审批",
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    if (cap > 0.0) {
                        LinearProgressIndicator(
                            progress = { (spent / cap).toFloat().coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(RoundedCornerShape(999.dp)),
                            color = HuangguoColors.FlameOrange,
                            trackColor = HuangguoColors.BorderSubtle
                        )
                    }
                    if (approval.estimatedCostCny > 0.0) {
                        Text(
                            text = "本步预计新增费用：¥${String.format(Locale.US, "%.2f", approval.estimatedCostCny)}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp
                        )
                    }
                }
            }

            when (approval.kind) {
                ApprovalKind.CHARACTER_PORTRAITS -> {
                    Button(
                        onClick = {
                            if (!isSubmittingApproval) {
                                onRespondApproval(approval.id, true, "")
                            }
                        },
                        enabled = !isSubmittingApproval,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isSubmittingApproval) "正在提交…" else "确认定妆，继续全自动出片",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = feedbackText,
                            onValueChange = { feedbackText = it },
                            enabled = !isSubmittingApproval,
                            placeholder = { Text("输入修改意见重绘…", fontSize = 12.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = HuangguoColors.MangoGold,
                                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                                focusedContainerColor = HuangguoColors.SurfaceCard,
                                unfocusedContainerColor = HuangguoColors.InsetSurface
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(
                                        approval.id,
                                        false,
                                        feedbackText.trim().ifBlank { "请根据原著细节重新绘制角色定妆照" }
                                    )
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 14.dp)
                        ) {
                            Text(
                                text = "重绘",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                ApprovalKind.BUDGET_LIMIT -> {
                    val baseCap = maxOf(
                        approval.budgetCapCny,
                        sessionState.approvalPolicy.budgetCapCny,
                        sessionState.spentCny
                    )
                    val nextCap = maxOf(baseCap, approval.currentSpentCny + approval.estimatedCostCny) + 200.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(approval.id, false, "用户选择暂停任务")
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("暂停", color = HuangguoColors.TextSecondary)
                        }
                        Button(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    val newPolicy = sessionState.approvalPolicy.copy(budgetCapCny = nextCap)
                                    onUpdatePolicyAndRespondApproval(newPolicy, approval.id, true, "")
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1.5f)
                        ) {
                            Text(
                                text = if (isSubmittingApproval) "正在提交…" else "提高至 ¥${String.format(java.util.Locale.ROOT, "%.2f", nextCap)} 并继续",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                ApprovalKind.COMIC_MUTATION -> {
                    Button(onClick = { onRespondApproval(approval.id, true, "") }, enabled = !isSubmittingApproval) {
                        Text("确认${approval.title}")
                    }
                    TextButton(onClick = { onRespondApproval(approval.id, false, "") }, enabled = !isSubmittingApproval) {
                        Text("取消，保留原稿")
                    }
                }
                ApprovalKind.STORYBOARD_REVIEW -> {
                    val review = approval.storyboard
                    var expanded by remember(approval.id) { mutableStateOf(false) }
                    if (review != null) {
                        TextButton(onClick = { expanded = true }) { Text("逐镜审阅 · 对照章节原文") }
                        if (expanded) AlertDialog(
                            onDismissRequest = { expanded = false },
                            title = { Text("${review.title} · ${review.ratio}") },
                            text = {
                                Column {
                                    Text("原文")
                                    Text(review.source, Modifier.heightIn(max = 156.dp).verticalScroll(rememberScrollState()))
                                    LazyColumn(Modifier.heightIn(max = 300.dp)) {
                                        itemsIndexed(review.shots) { _, shot ->
                                            Text("\n#${shot.shotIndex} · ${shot.id} · ${shot.durationSeconds} 秒 · ${shot.scale} / ${shot.cameraMovement}\n" +
                                                "${shot.visualPrompt}\n角色：${shot.characterIds.joinToString()} · 场景：${shot.sceneId}\n" +
                                                "对白：${shot.dialogue}\n旁白：${shot.narration}\n情绪：${shot.emotionMood} · 音效：${shot.sfxCue}")
                                        }
                                    }
                                }
                            },
                            confirmButton = { TextButton(onClick = { expanded = false }) { Text("返回审批") } }
                        )
                    } else Text("旧审批未绑定分镜版本，请重新核验。")
                    Button(
                        onClick = {
                            if (!isSubmittingApproval) {
                                onRespondApproval(approval.id, true, "")
                            }
                        },
                        enabled = review != null && !isSubmittingApproval,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isSubmittingApproval) "正在提交…" else "确认分镜，继续渲染成片",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = feedbackText,
                            onValueChange = { feedbackText = it },
                            enabled = !isSubmittingApproval,
                            placeholder = { Text("输入分镜修改意见…", fontSize = 12.5.sp) },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    onRespondApproval(
                                        approval.id,
                                        false,
                                        feedbackText.trim().ifBlank { "请调整本章分镜节奏" }
                                    )
                                }
                            },
                            enabled = !isSubmittingApproval,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                        ) {
                            Text("修改", color = HuangguoColors.TextPrimary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineVideoPreviewCard(
    videoPath: String,
    onPlayVideo: () -> Unit,
    onExportVideo: () -> Unit
) {
    val fileName = remember(videoPath) {
        File(videoPath).name.ifBlank { "章节成片.mp4" }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0F172A))
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
                .clickable(onClick = onPlayVideo)
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x66000000))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = HuangguoIcons.MovieCreation,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = fileName,
                    color = Color.White,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HuangguoColors.MangoGold),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放成片",
                    tint = Color.White,
                    modifier = Modifier.size(28.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.SurfaceCard)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onPlayVideo,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("播放成片", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = onExportVideo,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = HuangguoIcons.Publish,
                    contentDescription = null,
                    tint = HuangguoColors.TextPrimary,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text("导出相册", color = HuangguoColors.TextPrimary, fontSize = 12.5.sp)
            }
        }
    }
}

@Composable
private fun AgentComposerBar(
    text: String,
    onTextChange: (String) -> Unit,
    isRunning: Boolean,
    isImportingNovel: Boolean,
    hasProject: Boolean,
    hasCompletedEpisodes: Boolean,
    onOpenPlusMenu: () -> Unit,
    onImportNovelFile: () -> Unit,
    onQuickPrompt: (String) -> Unit,
    onSend: () -> Unit,
    onPauseRun: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.ObsidianBg)
            .windowInsetsPadding(WindowInsets.ime)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 暖沙快捷指令胶囊行（对齐 NativeChatActivity quickScroll）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WarmPaperSandChip(label = "导入小说") {
                if (!isImportingNovel) onImportNovelFile()
            }
            if (hasProject) {
                WarmPaperSandChip(label = "角色定妆") {
                    onQuickPrompt("请检查当前小说主要角色并生成真人定妆照供我确认")
                }
                WarmPaperSandChip(label = "生成第1集") {
                    onQuickPrompt("请按项目实际画幅和影视标准改编并生成第 1 集完整成片")
                }
                WarmPaperSandChip(label = "继续出片") {
                    onQuickPrompt("请继续推进当前小说尚未完成的下一集制作并汇报进度")
                }
                if (hasCompletedEpisodes) {
                    WarmPaperSandChip(label = "合成长片") {
                        onQuickPrompt("请把当前小说所有已完成章节按顺序合成一部完整长片 MP4")
                    }
                }
            } else {
                WarmPaperSandChip(label = "试做样片") {
                    onQuickPrompt("帮我创作一段 60 秒赛博修仙雨夜对决短剧，按项目实际画幅和影视标准出片")
                }
                WarmPaperSandChip(label = "古风悬疑") {
                    onQuickPrompt("帮我创作一段 60 秒唐代长安雨夜探案短片，先建角色定妆照给我确认")
                }
            }
        }

        // 28dp 全圆角纸白悬浮胶囊输入框（对齐 NativeChatActivity composer）
        val hasDraft = text.isNotBlank()
        val showStop = isRunning && !hasDraft
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(28.dp))
                .padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // 左侧 40dp 圆形暖沙 "+" 按钮
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(HuangguoColors.SandContainer)
                    .clickable(enabled = !isImportingNovel, onClick = onOpenPlusMenu),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "+",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Normal
                )
            }

            // 中间透明多行输入框
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            ) {
                if (text.isEmpty()) {
                    Text(
                        text = "输入需求，或点 + 导入 TXT / EPUB 小说…",
                        color = HuangguoColors.TextMuted,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = text,
                    onValueChange = onTextChange,
                    maxLines = 4,
                    textStyle = TextStyle(
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp
                    ),
                    cursorBrush = SolidColor(HuangguoColors.MangoGold),
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 右侧 40dp 圆形发送 (↑) / 停止 (■) 按钮
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            showStop -> HuangguoColors.CrimsonHot
                            hasDraft -> HuangguoColors.MangoGold
                            else -> HuangguoColors.SandContainer
                        }
                    )
                    .clickable(enabled = showStop || hasDraft) {
                        if (showStop) onPauseRun() else onSend()
                    },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (showStop) "■" else "↑",
                    color = if (showStop || hasDraft) Color.White else HuangguoColors.TextMuted,
                    fontSize = if (showStop) 14.sp else 18.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

private fun formatToolElapsed(startedAtMs: Long, finishedAtMs: Long): String {
    if (startedAtMs <= 0L || finishedAtMs <= startedAtMs) return ""
    val elapsedMs = finishedAtMs - startedAtMs
    return when {
        elapsedMs < 1000L -> "${elapsedMs}ms"
        elapsedMs < 60_000L -> String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
        else -> {
            val mins = elapsedMs / 60_000L
            val secs = (elapsedMs % 60_000L) / 1000L
            "${mins}m${secs}s"
        }
    }
}

private fun formatCleanProse(raw: String): AnnotatedString {
    val lines = raw.trim().lines()
    return buildAnnotatedString {
        lines.forEachIndexed { lineIndex, originalLine ->
            val cleanedLine = originalLine
                .replace(Regex("^#{1,6}\\s+"), "")
                .replace(Regex("^[-*]\\s+"), "• ")
            var cursor = 0
            val boldPattern = Regex("\\*\\*(.+?)\\*\\*")
            boldPattern.findAll(cleanedLine).forEach { match ->
                if (match.range.first > cursor) {
                    append(cleanedLine.substring(cursor, match.range.first).replace("`", ""))
                }
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)) {
                    append(match.groupValues[1].replace("`", ""))
                }
                cursor = match.range.last + 1
            }
            if (cursor < cleanedLine.length) {
                append(cleanedLine.substring(cursor).replace("`", ""))
            }
            if (lineIndex < lines.lastIndex) {
                append("\n")
            }
        }
    }
}
