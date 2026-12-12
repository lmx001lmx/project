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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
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
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AgentDirectorScreen(
    sessionState: AgentSessionState,
    projects: List<DramaProject>,
    activeProject: DramaProject?,
    episodes: List<Episode>,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    registryState: AgentModelRegistryState,
    onSendMessage: (text: String) -> Unit,
    onImportNovelFile: () -> Unit,
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onPauseRun: () -> Unit,
    onSelectProject: (String) -> Unit,
    onCreateNewNovelChat: () -> Unit,
    onOpenModelSettings: () -> Unit,
    onOpenLegacyStudio: (() -> Unit)? = null,
    onPlayVideo: (String) -> Unit,
    onExportVideo: (String) -> Unit,
    onMergeLongFilm: () -> Unit,
    onSaveProfile: (AgentModelProfile, String?) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onAssignSlot: (AgentModelSlot, String) -> Unit,
    onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    modifier: Modifier = Modifier,
    configuredKeyAliases: Set<String> = emptySet(),
    isImportingNovel: Boolean = false,
    onClearApiKey: (String) -> Unit = {},
    onDeleteProject: ((String) -> Unit)? = null,
    onUpdatePolicyAndRespondApproval: (
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String
    ) -> Unit = { newPolicy, approvalId, approved, feedback ->
        onUpdateApprovalPolicy(newPolicy)
        onRespondApproval(approvalId, approved, feedback)
    }
) {
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showBibleSheet by rememberSaveable { mutableStateOf(false) }
    var showInlineModelSettings by rememberSaveable { mutableStateOf(false) }
    var composerText by rememberSaveable { mutableStateOf("") }

    val openModelSettings: () -> Unit = {
        showInlineModelSettings = true
        onOpenModelSettings()
    }

    val readySlotCount = remember(registryState, configuredKeyAliases) {
        AgentModelSlot.entries.count { slot ->
            val profile = registryState.profileFor(slot)
            profile != null && (!profile.requiresApiKey || profile.apiKeyAlias in configuredKeyAliases)
        }
    }
    val isDirectorReady = remember(registryState, configuredKeyAliases) {
        val directorProfile = registryState.profileFor(AgentModelSlot.DIRECTOR)
        directorProfile != null &&
            (!directorProfile.requiresApiKey || directorProfile.apiKeyAlias in configuredKeyAliases)
    }

    BackHandler(enabled = showInlineModelSettings) {
        showInlineModelSettings = false
    }
    BackHandler(enabled = !showInlineModelSettings && drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    if (showInlineModelSettings) {
        AgentModelSettingsScreen(
            registryState = registryState,
            approvalPolicy = sessionState.approvalPolicy,
            onBack = { showInlineModelSettings = false },
            onSaveProfile = onSaveProfile,
            onDeleteProfile = onDeleteProfile,
            onAssignSlot = onAssignSlot,
            onUpdateApprovalPolicy = onUpdateApprovalPolicy,
            modifier = modifier,
            configuredKeyAliases = configuredKeyAliases,
            onClearApiKey = onClearApiKey
        )
        return
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = modifier,
        drawerContent = {
            AgentBookshelfDrawerContent(
                projects = projects,
                activeProjectId = activeProject?.id ?: sessionState.projectId.ifBlank { null },
                episodes = episodes,
                onSelectProject = onSelectProject,
                onCreateNewNovelChat = onCreateNewNovelChat,
                onPlayVideo = onPlayVideo,
                onMergeLongFilm = onMergeLongFilm,
                onOpenLegacyStudio = onOpenLegacyStudio,
                onCloseDrawer = { scope.launch { drawerState.close() } },
                onDeleteProject = onDeleteProject
            )
        }
    ) {
        Scaffold(
            containerColor = HuangguoColors.ObsidianBg,
            topBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AgentDirectorTopBar(
                        title = activeProject?.title?.ifBlank { sessionState.projectTitle }
                            ?: sessionState.projectTitle.ifBlank { "长篇小说 AI 影视总导演" },
                        isRunning = sessionState.isRunning,
                        isDirectorReady = isDirectorReady,
                        activeStatusText = sessionState.activeStatusText,
                        hasPendingApproval = sessionState.pendingApproval != null,
                        spentCny = sessionState.spentCny,
                        onOpenDrawer = { scope.launch { drawerState.open() } },
                        onOpenBible = { showBibleSheet = true },
                        onOpenModelSettings = openModelSettings
                    )
                    if (isImportingNovel) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(HuangguoColors.AccentSoftBg)
                        ) {
                            Text(
                                text = "正在解析并导入小说文件…",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(2.5.dp),
                                color = HuangguoColors.MangoGold,
                                trackColor = HuangguoColors.BorderSubtle
                            )
                        }
                    }
                }
            },
            bottomBar = {
                AgentComposerBar(
                    text = composerText,
                    onTextChange = { composerText = it },
                    isRunning = sessionState.isRunning,
                    isImportingNovel = isImportingNovel,
                    onImportNovelFile = onImportNovelFile,
                    onSend = {
                        val trimmed = composerText.trim()
                        if (trimmed.isNotEmpty()) {
                            onSendMessage(trimmed)
                            composerText = ""
                        }
                    },
                    onPauseRun = onPauseRun
                )
            }
        ) { innerPadding ->
            val pendingApproval = sessionState.pendingApproval
            if (sessionState.messages.isEmpty() && pendingApproval == null) {
                AgentEmptyWelcomeHero(
                    readySlotCount = readySlotCount,
                    isDirectorReady = isDirectorReady,
                    onImportNovelFile = onImportNovelFile,
                    onQuickPrompt = onSendMessage,
                    onOpenModelSettings = openModelSettings,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                )
            } else {
                val listState = rememberLazyListState()
                val lastMessage = sessionState.messages.lastOrNull()
                val totalItems = sessionState.messages.size + if (pendingApproval != null) 1 else 0
                LaunchedEffect(
                    totalItems,
                    lastMessage?.content?.length,
                    lastMessage?.toolInvocations?.size,
                    pendingApproval?.id
                ) {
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

                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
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
                                    onExportVideo = onExportVideo
                                )
                            }
                        }
                    }

                    if (pendingApproval != null) {
                        item(key = "pending_approval_${pendingApproval.id}") {
                            AgentApprovalCard(
                                approval = pendingApproval,
                                sessionState = sessionState,
                                onRespondApproval = onRespondApproval,
                                onUpdatePolicyAndRespondApproval = onUpdatePolicyAndRespondApproval
                            )
                        }
                    }
                }
            }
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
}

@Composable
private fun AgentDirectorTopBar(
    title: String,
    isRunning: Boolean,
    isDirectorReady: Boolean,
    activeStatusText: String,
    hasPendingApproval: Boolean,
    spentCny: Double,
    onOpenDrawer: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenModelSettings: () -> Unit
) {
    val dotColor = when {
        hasPendingApproval -> HuangguoColors.FlameOrange
        isRunning -> HuangguoColors.MangoGold
        !isDirectorReady -> HuangguoColors.FlameOrange
        else -> HuangguoColors.EmeraldDone
    }
    val statusText = when {
        hasPendingApproval -> "等待导演确认"
        isRunning -> activeStatusText.ifBlank { "总导演调度中…" }
        !isDirectorReady -> "待配置总导演密钥"
        spentCny > 0.0 -> "总导演就绪 · 已用 ¥${String.format(Locale.US, "%.1f", spentCny)}"
        else -> "总导演就绪"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.SurfaceCard)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(onClick = onOpenDrawer) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = "打开小说书架",
                    tint = HuangguoColors.TextPrimary
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val highlightStatus = isRunning || hasPendingApproval || !isDirectorReady
                Row(
                    modifier = if (!isDirectorReady && !isRunning && !hasPendingApproval) {
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .clickable(onClick = onOpenModelSettings)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    } else {
                        Modifier
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = statusText,
                        color = when {
                            !isDirectorReady && !isRunning && !hasPendingApproval -> HuangguoColors.WarningInk
                            highlightStatus -> dotColor
                            else -> HuangguoColors.TextMuted
                        },
                        fontSize = 11.5.sp,
                        fontWeight = if (highlightStatus) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            TopBarActionPill(
                icon = HuangguoIcons.Bookmark,
                label = "设定集",
                onClick = onOpenBible
            )
            TopBarActionPill(
                icon = HuangguoIcons.Tune,
                label = "模型",
                onClick = onOpenModelSettings
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        HorizontalDivider(color = HuangguoColors.BorderSubtle)
    }
}

@Composable
private fun TopBarActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = HuangguoColors.TextSecondary,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = label,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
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
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(18.dp, 4.dp, 18.dp, 18.dp))
                .background(HuangguoColors.MangoGold)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text(
                text = message.content,
                color = Color.White,
                fontSize = 14.sp,
                lineHeight = 20.sp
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
    onExportVideo: (String) -> Unit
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
                    InlineToolInvocationCard(invocation = invocation)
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
    }
}

@Composable
private fun InlineToolInvocationCard(invocation: AgentToolInvocation) {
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
                .clickable(enabled = hasExpandableDetails) { expanded = !expanded }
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
                    contentDescription = null,
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier.size(16.dp)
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
    onRespondApproval: (requestId: String, approved: Boolean, feedback: String) -> Unit,
    onUpdatePolicyAndRespondApproval: (
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String
    ) -> Unit
) {
    var feedbackText by rememberSaveable(approval.id) { mutableStateOf("") }
    var isSubmittingApproval by remember(approval.id) { mutableStateOf(false) }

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
                val cap = (if (approval.budgetCapCny > 0.0) approval.budgetCapCny else sessionState.approvalPolicy.budgetCapCny)
                    .coerceAtLeast(1.0)
                val spent = maxOf(approval.currentSpentCny, sessionState.spentCny).coerceAtLeast(0.0)
                val progress = (spent / cap).toFloat().coerceIn(0f, 1f)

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
                            text = "已用 ¥${String.format(Locale.US, "%.2f", spent)}",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "当前上限 ¥${String.format(Locale.US, "%.0f", cap)}",
                            color = HuangguoColors.WarningInk,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(7.dp)
                            .clip(RoundedCornerShape(999.dp)),
                        color = HuangguoColors.FlameOrange,
                        trackColor = HuangguoColors.BorderSubtle
                    )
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
                                isSubmittingApproval = true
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
                                    isSubmittingApproval = true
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
                    val nextCap = baseCap + 200.0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (!isSubmittingApproval) {
                                    isSubmittingApproval = true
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
                                    isSubmittingApproval = true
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
                                text = if (isSubmittingApproval) "正在提交…" else "提高预算并继续",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                ApprovalKind.STORYBOARD_REVIEW -> {
                    Button(
                        onClick = {
                            if (!isSubmittingApproval) {
                                isSubmittingApproval = true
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
                                    isSubmittingApproval = true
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
    onImportNovelFile: () -> Unit,
    onSend: () -> Unit,
    onPauseRun: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.SurfaceCard)
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
    ) {
        HorizontalDivider(color = HuangguoColors.BorderSubtle)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    .clickable(enabled = !isImportingNovel, onClick = onImportNovelFile),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = "导入小说文件",
                    tint = HuangguoColors.TextPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }

            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                placeholder = {
                    Text(
                        text = "告诉总导演你要制作哪几章、画风或要求…",
                        color = HuangguoColors.TextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                maxLines = 4,
                shape = RoundedCornerShape(20.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HuangguoColors.MangoGold,
                    unfocusedBorderColor = HuangguoColors.BorderSubtle,
                    focusedContainerColor = HuangguoColors.SurfaceCard,
                    unfocusedContainerColor = HuangguoColors.InsetSurface,
                    focusedTextColor = HuangguoColors.TextPrimary,
                    unfocusedTextColor = HuangguoColors.TextPrimary
                ),
                modifier = Modifier.weight(1f)
            )

            val sendEnabled = text.isNotBlank()
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isRunning -> HuangguoColors.CrimsonHot
                            sendEnabled -> HuangguoColors.MangoGold
                            else -> HuangguoColors.SurfaceElevated
                        }
                    )
                    .clickable(enabled = isRunning || sendEnabled) {
                        if (isRunning) onPauseRun() else onSend()
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isRunning) {
                        HuangguoIcons.Pause
                    } else {
                        Icons.AutoMirrored.Rounded.Send
                    },
                    contentDescription = if (isRunning) "暂停运行" else "发送给总导演",
                    tint = if (isRunning || sendEnabled) Color.White else HuangguoColors.TextMuted,
                    modifier = Modifier.size(20.dp)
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
