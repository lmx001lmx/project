package com.huangguo.drama.ui.agent

import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.domain.model.TtsProviderType

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderCatalog
import com.huangguo.drama.agent.AgentProviderConnectionGroup
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentProviderProbeResult
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

private val CORE_SLOTS = listOf(
    AgentModelSlot.DIRECTOR,
    AgentModelSlot.IMAGE,
    AgentModelSlot.VIDEO,
    AgentModelSlot.VOICE
)

private val ADVANCED_SLOTS = listOf(
    AgentModelSlot.SCRIPT,
    AgentModelSlot.VISION
)

@Composable
fun AgentModelSettingsScreen(
    registryState: AgentModelRegistryState,
    @Suppress("UNUSED_PARAMETER") approvalPolicy: AgentApprovalPolicy,
    onBack: () -> Unit,
    onSaveProfile: suspend (AgentModelProfile, String?) -> Result<Unit>,
    onDeleteProfile: suspend (String) -> Result<Unit>,
    onAssignSlot: suspend (AgentModelSlot, String) -> Result<Unit>,
    @Suppress("UNUSED_PARAMETER") onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    modifier: Modifier = Modifier,
    configuredKeyAliases: Set<String> = emptySet(),
    onProbeProvider: (suspend (AgentProviderKind, String, String?, String?) -> AgentProviderProbeResult)? = null
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var editingProfile by remember { mutableStateOf<AgentModelProfile?>(null) }
    var isCreatingNewProfile by remember { mutableStateOf(false) }
    var draftTemplateProfile by remember { mutableStateOf<AgentModelProfile?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<AgentModelProfile?>(null) }

    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var savedRevision by remember { mutableIntStateOf(0) }
    fun submit(action: suspend () -> Result<Unit>, success: () -> Unit = {}) {
        if (saving) return
        saving = true
        scope.launch {
            try {
                runCatchingCancellable { action().getOrThrow() }.fold({
                    savedRevision++
                    success()
                }, { err ->
                    failure = if (err is IllegalArgumentException) "模型或连接与槽位不兼容，请检查协议和地址。"
                        else "保存失败，请检查密钥库和存储空间，草稿已保留。"
                })
            } finally { saving = false }
        }
    }

    val profileById = remember(registryState.profiles) {
        registryState.profiles.associateBy { it.id }
    }
    val connectionGroups = remember(registryState.profiles, configuredKeyAliases) {
        AgentProviderCatalog.groupProfilesByConnection(registryState.profiles, configuredKeyAliases)
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.ObsidianBg)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        onClick = onBack,
                        shape = RoundedCornerShape(12.dp),
                        color = HuangguoColors.SurfaceCard,
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                    ) {
                        Text(
                            text = "← 返回",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        )
                    }
                    Text(
                        text = "模型与服务商",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Plan B Dual-Tab bar: 场景分工 | 服务商与模型
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tabs = listOf(
                        "场景分工",
                        "服务商与模型 (${connectionGroups.size})"
                    )
                    tabs.forEachIndexed { index, label ->
                        val active = selectedTab == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                                .clickable { selectedTab = index }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 13.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (selectedTab == 1) {
                ExtendedFloatingActionButton(
                    onClick = {
                        editingProfile = null
                        draftTemplateProfile = null
                        isCreatingNewProfile = true
                    },
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "添加服务商 / 模型",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    ) { innerPadding ->
        if (selectedTab == 0) {
            SlotRoutingTabContent(
                registryState = registryState,
                profileById = profileById,
                configuredKeyAliases = configuredKeyAliases,
                onAssignSlot = { slot, id -> submit({ onAssignSlot(slot, id) }) },
                onUpdateProfileThinking = { profile, enabled, effort ->
                    submit({ onSaveProfile(profile.copy(thinkingEnabled = enabled, thinkingEffort = effort), null) })
                },
                onEditProfile = { profile ->
                    editingProfile = profile
                    draftTemplateProfile = null
                    isCreatingNewProfile = false
                },
                onJumpToProviders = { selectedTab = 1 },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else {
            ProviderConnectionsTabContent(
                savedRevision = savedRevision,
                registryState = registryState,
                connectionGroups = connectionGroups,
                onAddFromPreset = { preset ->
                    editingProfile = null
                    draftTemplateProfile = AgentProviderCatalog.buildTemplateProfileFromPreset(preset)
                    isCreatingNewProfile = true
                },
                onAddSiblingModel = { group, modelId ->
                    val sibling = AgentProviderCatalog.buildSiblingProfileForConnection(group)
                    editingProfile = null
                    draftTemplateProfile = if (!modelId.isNullOrBlank()) {
                        sibling.copy(
                            modelName = modelId,
                            name = "${group.title} · $modelId"
                        )
                    } else {
                        sibling
                    }
                    isCreatingNewProfile = true
                },
                onEditProfile = { profile ->
                    editingProfile = profile
                    draftTemplateProfile = null
                    isCreatingNewProfile = false
                },
                onRequestDeleteProfile = { profile ->
                    pendingDeleteProfile = profile
                },
                onProbeProvider = onProbeProvider,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }

    if (isCreatingNewProfile || editingProfile != null) {
        val currentEditing = editingProfile
        val seedProfile = currentEditing ?: draftTemplateProfile
        val hasStoredKey = seedProfile != null &&
            seedProfile.requiresApiKey &&
            seedProfile.apiKeyAlias.isNotBlank() &&
            seedProfile.apiKeyAlias in configuredKeyAliases
        AgentModelProfileEditorDialog(
            initialProfile = currentEditing,
            templateProfile = draftTemplateProfile,
            boundSlots = if (currentEditing != null) {
                registryState.assignments.filterValues { it == currentEditing.id }.keys
            } else {
                emptySet()
            },
            seedHasKey = hasStoredKey,
            saving = saving,
            siblings = registryState.profiles.filter {
                it.id != currentEditing?.id && it.apiKeyAlias.isNotBlank() && it.apiKeyAlias == seedProfile?.apiKeyAlias
            }.map { it.name },
            onDismiss = {
                isCreatingNewProfile = false
                editingProfile = null
                draftTemplateProfile = null
            },
            onConfirm = { profile, newApiKey ->
                submit({ onSaveProfile(profile, newApiKey) }) {
                    isCreatingNewProfile = false
                    editingProfile = null
                    draftTemplateProfile = null
                }
            },
            onProbeProvider = onProbeProvider
        )
    }

    val deleteTarget = pendingDeleteProfile
    if (deleteTarget != null) {
        val usedBySlots = registryState.assignments.filterValues { it == deleteTarget.id }.keys
        AlertDialog(
            onDismissRequest = { if (!saving) pendingDeleteProfile = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "删除模型配置",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = if (usedBySlots.isNotEmpty()) {
                        "「${deleteTarget.name}」当前正分配给 ${usedBySlots.joinToString("、") { it.label }}，删除后相关槽位将自动解绑或回退。确认删除？"
                    } else {
                        "确定要从服务商连接中删除「${deleteTarget.name}」吗？"
                    },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        submit({ onDeleteProfile(deleteTarget.id) }) { pendingDeleteProfile = null }
                    },
                    enabled = !saving,
                    colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.CrimsonHot)
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { if (!saving) pendingDeleteProfile = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
    failure?.let { message ->
        AlertDialog(onDismissRequest = { failure = null }, title = { Text("配置未提交") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { failure = null }) { Text("返回修改") } })
    }
}

@Composable
private fun SlotRoutingTabContent(
    registryState: AgentModelRegistryState,
    profileById: Map<String, AgentModelProfile>,
    configuredKeyAliases: Set<String>,
    onAssignSlot: (AgentModelSlot, String) -> Unit,
    onUpdateProfileThinking: (AgentModelProfile, Boolean, AgentThinkingEffort) -> Unit,
    onEditProfile: (AgentModelProfile) -> Unit,
    onJumpToProviders: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAdvancedSlots by rememberSaveable { mutableStateOf(false) }

    val coreReadyCount = CORE_SLOTS.count { slot ->
        registryState.profileFor(slot)?.readyFor(slot, configuredKeyAliases) == true
    }
    val directorProfile = registryState.profileFor(AgentModelSlot.DIRECTOR)
    val directorReady = directorProfile?.readyFor(AgentModelSlot.DIRECTOR, configuredKeyAliases) == true

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Overview Readiness Banner
        item(key = "readiness_summary") {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = HuangguoColors.SurfaceCard,
                border = BorderStroke(
                    1.dp,
                    if (directorReady) HuangguoColors.EmeraldDone.copy(alpha = 0.35f)
                    else HuangguoColors.MangoGold.copy(alpha = 0.45f)
                )
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (directorReady) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = if (directorReady) HuangguoColors.EmeraldDone else HuangguoColors.MangoGold,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (directorReady) {
                                "核心场景已就绪 $coreReadyCount / ${CORE_SLOTS.size}"
                            } else {
                                "先配置「总控导演」API Key 即可开始对话制片"
                            },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onJumpToProviders,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "管服务商 →",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Text(
                        text = "在「服务商与模型」填一次 API Key 即可复用多个模型；未配绘图/视频/配音时自动用本地演练兜底。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
            }
        }

        // Core 4 Slots (DIRECTOR with inline Thinking Mode controls, IMAGE, VIDEO, VOICE)
        items(CORE_SLOTS, key = { it.name }) { slot ->
            val assignedId = registryState.assignments[slot]
            val assignedProfile = assignedId?.let { profileById[it] }
            SlotRoutingCard(
                slot = slot,
                assignedProfile = assignedProfile,
                allProfiles = registryState.profiles,
                configuredKeyAliases = configuredKeyAliases,
                showThinkingControls = slot == AgentModelSlot.DIRECTOR,
                onSelectProfile = { profileId -> onAssignSlot(slot, profileId) },
                onUpdateThinking = { enabled, effort ->
                    if (assignedProfile != null) {
                        onUpdateProfileThinking(assignedProfile, enabled, effort)
                    }
                },
                onEditAssignedProfile = {
                    if (assignedProfile != null) onEditProfile(assignedProfile)
                },
                onOpenProviders = onJumpToProviders
            )
        }

        // Collapsible Advanced Override Slots (SCRIPT & VISION)
        item(key = "advanced_slots_toggle") {
            val advancedSummary = ADVANCED_SLOTS.joinToString(" · ") { slot ->
                val p = registryState.profileFor(slot)
                "${slot.label}: ${p?.modelName?.ifBlank { p.name } ?: "默认"}"
            }
            Surface(
                onClick = { showAdvancedSlots = !showAdvancedSlots },
                shape = RoundedCornerShape(14.dp),
                color = HuangguoColors.InsetSurface,
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "高级槽位独立覆盖（编剧改编 / 视觉质检）",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = advancedSummary,
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = if (showAdvancedSlots) {
                            Icons.Rounded.KeyboardArrowUp
                        } else {
                            Icons.Rounded.KeyboardArrowDown
                        },
                        contentDescription = null,
                        tint = HuangguoColors.TextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (showAdvancedSlots) {
            items(ADVANCED_SLOTS, key = { it.name }) { slot ->
                val assignedId = registryState.assignments[slot]
                val assignedProfile = assignedId?.let { profileById[it] }
                SlotRoutingCard(
                    slot = slot,
                    assignedProfile = assignedProfile,
                    allProfiles = registryState.profiles,
                    configuredKeyAliases = configuredKeyAliases,
                    showThinkingControls = false,
                    onSelectProfile = { profileId -> onAssignSlot(slot, profileId) },
                    onUpdateThinking = { _, _ -> },
                    onEditAssignedProfile = {
                        if (assignedProfile != null) onEditProfile(assignedProfile)
                    },
                    onOpenProviders = onJumpToProviders
                )
            }
        }

        item(key = "bottom_spacer") {
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

private fun AgentModelProfile.readyFor(slot: AgentModelSlot, aliases: Set<String>): Boolean =
    supportsSlot(slot) && credentialsReady(aliases)

@Composable
private fun SlotRoutingCard(
    slot: AgentModelSlot,
    assignedProfile: AgentModelProfile?,
    allProfiles: List<AgentModelProfile>,
    configuredKeyAliases: Set<String>,
    showThinkingControls: Boolean,
    onSelectProfile: (String) -> Unit,
    onUpdateThinking: (Boolean, AgentThinkingEffort) -> Unit,
    onEditAssignedProfile: () -> Unit,
    onOpenProviders: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val compatibleProfiles = remember(allProfiles, slot) {
        allProfiles.filter { it.supportsSlot(slot) }
    }
    val hasValidKey = assignedProfile != null && assignedProfile.readyFor(slot, configuredKeyAliases)

    val (statusLabel, statusBg, statusFg) = when {
        assignedProfile == null -> Triple(
            if (slot.isRequired) "未绑定" else "自动兜底",
            if (slot.isRequired) HuangguoColors.ErrorSoftBg else HuangguoColors.InsetSurface,
            if (slot.isRequired) HuangguoColors.ErrorInk else HuangguoColors.TextMuted
        )
        !hasValidKey -> Triple("缺密钥", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
        else -> Triple("已就绪", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = slot.label,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                if (slot == AgentModelSlot.DIRECTOR) {
                    Text(
                        text = "主脑",
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = statusLabel,
                    color = statusFg,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            Text(
                text = slot.subtitle,
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp,
                lineHeight = 17.sp
            )

            // Model dropdown selector + quick edit button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .clickable { menuExpanded = true }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = assignedProfile?.name ?: "点击选择模型配置…",
                                color = if (assignedProfile != null) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (assignedProfile != null) {
                                Text(
                                    text = "${assignedProfile.providerKind.label} · ${assignedProfile.modelName.ifBlank { "未设模型名" }}",
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "选择模型",
                            tint = HuangguoColors.TextSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.background(HuangguoColors.SurfaceCard)
                    ) {
                        if (compatibleProfiles.isEmpty()) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "暂无兼容模型，去「服务商与模型」添加",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onOpenProviders()
                                }
                            )
                        } else {
                            compatibleProfiles.forEach { candidate ->
                                val isReady = candidate.readyFor(slot, configuredKeyAliases)
                                DropdownMenuItem(
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = candidate.name,
                                                    color = HuangguoColors.TextPrimary,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = if (candidate.id == assignedProfile?.id) {
                                                        FontWeight.Bold
                                                    } else {
                                                        FontWeight.Medium
                                                    }
                                                )
                                                if (!isReady) {
                                                    Text(
                                                        text = "(缺密钥)",
                                                        color = HuangguoColors.WarningInk,
                                                        fontSize = 11.sp
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "${candidate.providerKind.label} · ${candidate.modelName}" +
                                                    if (candidate.thinkingEnabled && candidate.supportsThinkingConfig) {
                                                        " · 思考:${candidate.thinkingEffort.shortLabel}"
                                                    } else "",
                                                color = HuangguoColors.TextMuted,
                                                fontSize = 11.5.sp
                                            )
                                        }
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        onSelectProfile(candidate.id)
                                    }
                                )
                            }
                        }
                    }
                }

                if (assignedProfile != null) {
                    Surface(
                        onClick = onEditAssignedProfile,
                        shape = RoundedCornerShape(10.dp),
                        color = HuangguoColors.InsetSurface,
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "编辑当前模型",
                            tint = HuangguoColors.TextSecondary,
                            modifier = Modifier
                                .padding(10.dp)
                                .size(18.dp)
                        )
                    }
                }
            }

            // Inline Thinking Mode switch + Low/Medium/High/Max selector for Director Agent
            if (showThinkingControls && assignedProfile != null && assignedProfile.supportsThinkingConfig) {
                ThinkingModeControlPanel(
                    enabled = assignedProfile.thinkingEnabled,
                    effort = assignedProfile.thinkingEffort,
                    onToggleEnabled = { nextEnabled ->
                        onUpdateThinking(nextEnabled, assignedProfile.thinkingEffort)
                    },
                    onSelectEffort = { nextEffort ->
                        onUpdateThinking(true, nextEffort)
                    }
                )
            }
        }
    }
}

@Composable
internal fun ThinkingModeControlPanel(
    enabled: Boolean,
    effort: AgentThinkingEffort,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectEffort: (AgentThinkingEffort) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(
                1.dp,
                if (enabled) HuangguoColors.MangoGold.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "思考模式（Thinking）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (enabled) {
                        Text(
                            text = effort.shortLabel,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = if (enabled) effort.subtitle else "开启后可按 Low / Medium / High / Max 调节总脑推理深度",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = HuangguoColors.MangoGold
                )
            )
        }

        AnimatedVisibility(visible = enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AgentThinkingEffort.entries.forEach { level ->
                    val selected = effort == level
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard
                            )
                            .border(
                                1.dp,
                                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(9.dp)
                            )
                            .clickable { onSelectEffort(level) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = level.shortLabel,
                            color = if (selected) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderConnectionsTabContent(
    savedRevision: Int,
    registryState: AgentModelRegistryState,
    connectionGroups: List<AgentProviderConnectionGroup>,
    onAddFromPreset: (com.huangguo.drama.agent.AgentProviderPreset) -> Unit,
    onAddSiblingModel: (AgentProviderConnectionGroup, String?) -> Unit,
    onEditProfile: (AgentModelProfile) -> Unit,
    onRequestDeleteProfile: (AgentModelProfile) -> Unit,
    onProbeProvider: (suspend (AgentProviderKind, String, String?, String?) -> AgentProviderProbeResult)?,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val probeResults = remember(savedRevision) { mutableStateMapOf<String, AgentProviderProbeResult>() }
    val probingKeys = remember(savedRevision) { mutableStateMapOf<String, Boolean>() }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Quick Provider Presets Strip
        item(key = "preset_strip") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "常用服务商一键添加",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AgentProviderCatalog.PRESETS.forEach { preset ->
                        Surface(
                            onClick = { onAddFromPreset(preset) },
                            shape = RoundedCornerShape(18.dp),
                            color = HuangguoColors.SurfaceElevated,
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                        ) {
                            Text(
                                text = "+ ${preset.shortLabel}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
            }
        }

        if (connectionGroups.isEmpty()) {
            item(key = "empty_connections") {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = HuangguoColors.SurfaceCard,
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "尚未接入任何服务商",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "点上方厂商预设（如 DeepSeek、Gemini、Claude、OpenRouter）一键建连，同一服务商下可复用密钥添加多个模型。",
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                    }
                }
            }
        } else {
            items(connectionGroups, key = { it.connectionKey }) { group ->
                val isProbing = probingKeys[group.connectionKey] == true
                val probeResult = probeResults[group.connectionKey]
                ProviderConnectionCard(
                    group = group,
                    assignments = registryState.assignments,
                    isProbing = isProbing,
                    probeResult = probeResult,
                    canProbe = onProbeProvider != null,
                    onProbe = {
                        val prober = onProbeProvider ?: return@ProviderConnectionCard
                        if (isProbing) return@ProviderConnectionCard
                        probingKeys[group.connectionKey] = true
                        scope.launch {
                            val result = runCatchingCancellable {
                                prober(group.providerKind, group.baseUrl, null, group.apiKeyAlias)
                            }.getOrElse { err ->
                                AgentProviderProbeResult(ok = false, message = "检测失败，请检查连接及密钥")
                            }
                            probeResults[group.connectionKey] = result
                            probingKeys[group.connectionKey] = false
                        }
                    },
                    onAddSiblingModel = { modelId -> onAddSiblingModel(group, modelId) },
                    onEditProfile = onEditProfile,
                    onDeleteProfile = onRequestDeleteProfile
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderConnectionCard(
    group: AgentProviderConnectionGroup,
    assignments: Map<AgentModelSlot, String>,
    isProbing: Boolean,
    probeResult: AgentProviderProbeResult?,
    canProbe: Boolean,
    onProbe: () -> Unit,
    onAddSiblingModel: (String?) -> Unit,
    onEditProfile: (AgentModelProfile) -> Unit,
    onDeleteProfile: (AgentModelProfile) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Provider Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (group.hasStoredKey) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk
                        )
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.title,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (group.baseUrl.isNotBlank()) {
                        Text(
                            text = group.baseUrl,
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Text(
                    text = when {
                        !group.requiresApiKey -> "免 Key"
                        group.hasStoredKey -> "密钥已配置"
                        else -> "待填密钥"
                    },
                    color = if (group.hasStoredKey) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (group.hasStoredKey) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
                        )
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            // Action bar: Probe & Fetch Models + Add Sibling Model
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (canProbe) {
                    OutlinedButton(
                        onClick = onProbe,
                        enabled = !isProbing,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        if (isProbing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = HuangguoColors.MangoGold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (isProbing) "测通中…" else "测通 / 拉模型",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                OutlinedButton(
                    onClick = { onAddSiblingModel(null) },
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "复用此连接加模型",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Probe Result Banner + Discovered Models
            if (probeResult != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (probeResult.ok) HuangguoColors.SuccessSoftBg else HuangguoColors.ErrorSoftBg
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = probeResult.message,
                        color = if (probeResult.ok) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                    if (probeResult.models.isNotEmpty()) {
                        val existingModelNames = group.profiles.map { it.modelName.trim() }.toSet()
                        val selectable = probeResult.models.filterNot { it in existingModelNames }.take(12)
                        if (selectable.isNotEmpty()) {
                            Text(
                                text = "点击下方模型直接添加到此连接：",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                selectable.forEach { modelId ->
                                    Surface(
                                        onClick = { onAddSiblingModel(modelId) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = HuangguoColors.SurfaceCard,
                                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                                    ) {
                                        Text(
                                            text = "+ $modelId",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = HuangguoColors.BorderSubtle)

            // Models under this connection
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                group.profiles.forEach { profile ->
                    val boundSlots = assignments.filterValues { it == profile.id }.keys
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .clickable { onEditProfile(profile) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = profile.name,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = profile.modelName.ifBlank { "未填写模型 ID" },
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                boundSlots.forEach { slot ->
                                    LibraryStatPill(
                                        text = slot.label,
                                        bg = HuangguoColors.InfoSoftBg,
                                        fg = HuangguoColors.MangoGold
                                    )
                                }
                                if (profile.supportsThinkingConfig && profile.thinkingEnabled) {
                                    LibraryStatPill(
                                        text = "思考·${profile.thinkingEffort.shortLabel}",
                                        bg = HuangguoColors.WarningSoftBg,
                                        fg = HuangguoColors.WarningInk
                                    )
                                }
                                LibraryStatPill(text = "并发 ${profile.maxConcurrency}")
                                LibraryStatPill(text = "${profile.timeoutSec}s")
                            }
                        }

                        IconButton(
                            onClick = { onEditProfile(profile) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = "编辑",
                                tint = HuangguoColors.TextSecondary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = { onDeleteProfile(profile) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "删除",
                                tint = HuangguoColors.CrimsonHot,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryStatPill(
    text: String,
    bg: Color = HuangguoColors.SurfaceCard,
    fg: Color = HuangguoColors.TextSecondary
) {
    Text(
        text = text,
        color = fg,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentModelProfileEditorDialog(
    initialProfile: AgentModelProfile?,
    templateProfile: AgentModelProfile?,
    boundSlots: Set<AgentModelSlot>,
    seedHasKey: Boolean,
    siblings: List<String>,
    saving: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (AgentModelProfile, String?) -> Unit,
    onProbeProvider: (suspend (AgentProviderKind, String, String?, String?) -> AgentProviderProbeResult)?
) {
    val seed = initialProfile ?: templateProfile
    val isEditing = initialProfile != null
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf(seed?.name ?: "") }
    var providerKind by remember { mutableStateOf(seed?.providerKind ?: AgentProviderKind.OPENAI_COMPATIBLE) }
    var baseUrl by remember { mutableStateOf(seed?.baseUrl ?: "https://api.openai.com/v1") }
    var modelName by remember { mutableStateOf(seed?.modelName ?: "") }
    val connection = providerKind to AgentProviderCatalog.normalizeConnectionUrl(baseUrl)
    val sameConnection = seed?.sameConnection(providerKind, baseUrl) == true
    val hasStoredKey = sameConnection && seedHasKey
    var voiceProvider by remember(providerKind) { mutableStateOf(seed?.voiceProvider.takeIf { seed?.providerKind == providerKind }) }
    var apiKeyInput by remember(connection) { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var clearedExistingKey by remember(connection) { mutableStateOf(false) }

    var thinkingEnabled by remember { mutableStateOf(seed?.thinkingEnabled ?: false) }
    var thinkingEffort by remember { mutableStateOf(seed?.thinkingEffort ?: AgentThinkingEffort.MEDIUM) }

    var maxConcurrencyText by remember { mutableStateOf((seed?.maxConcurrency ?: 2).toString()) }
    var rpmLimitText by remember { mutableStateOf((seed?.rpmLimit ?: 30).toString()) }
    var timeoutSecText by remember { mutableStateOf((seed?.timeoutSec ?: 120).toString()) }
    var temperatureText by remember { mutableStateOf((seed?.temperature ?: 0.2).toString()) }
    var maxTokensText by remember { mutableStateOf((seed?.maxTokens ?: 8192).toString()) }
    var showAdvanced by remember { mutableStateOf(false) }
    var providerMenuExpanded by remember { mutableStateOf(false) }

    var isProbing by remember(connection, apiKeyInput, clearedExistingKey) { mutableStateOf(false) }
    var probeResult by remember(connection, apiKeyInput, clearedExistingKey) { mutableStateOf<AgentProviderProbeResult?>(null) }

    val availableKinds = remember(boundSlots, baseUrl) {
        if (boundSlots.isEmpty()) AgentProviderKind.entries
        else AgentProviderKind.entries.filter { kind ->
            val probe = AgentModelProfile(
                id = "probe",
                name = "",
                providerKind = kind,
                baseUrl = if (kind == AgentProviderKind.LOCAL_BUILTIN) "" else baseUrl.trim(),
                modelName = "m",
                apiKeyAlias = ""
            )
            boundSlots.all { slot -> probe.supportsSlot(slot) }
        }
    }

    val requiresApiKey = providerKind != AgentProviderKind.LOCAL_BUILTIN
    val supportsThinking = (providerKind == AgentProviderKind.OPENAI_COMPATIBLE && AgentProviderCatalog.isReasoningChatModel(modelName)) ||
        providerKind == AgentProviderKind.GEMINI ||
        providerKind == AgentProviderKind.ANTHROPIC

    val trimmedBaseUrl = baseUrl.trim()
    val isBaseUrlInvalid = requiresApiKey && trimmedBaseUrl.isNotBlank() &&
        !trimmedBaseUrl.startsWith("http://", ignoreCase = true) &&
        !trimmedBaseUrl.startsWith("https://", ignoreCase = true)
    val parsedConcurrency = maxConcurrencyText.trim().toIntOrNull()
    val isConcurrencyOutOfRange = parsedConcurrency == null || parsedConcurrency !in 1..8
    val parsedRpm = rpmLimitText.trim().toIntOrNull()
    val isRpmOutOfRange = parsedRpm == null || parsedRpm !in 1..600
    val parsedTimeout = timeoutSecText.trim().toIntOrNull()
    val isTimeoutOutOfRange = parsedTimeout == null || parsedTimeout !in 15..600
    val parsedTemp = temperatureText.trim().toDoubleOrNull()
    val isTempOutOfRange = parsedTemp == null || parsedTemp !in 0.0..2.0
    val parsedMaxTokens = maxTokensText.trim().toIntOrNull()
    val isMaxTokensOutOfRange = parsedMaxTokens == null || parsedMaxTokens !in 256..131072

    val canSave = !saving && providerKind in availableKinds && name.isNotBlank() &&
        modelName.isNotBlank() &&
        !isBaseUrlInvalid &&
        (!requiresApiKey || trimmedBaseUrl.isNotBlank()) &&
        !isConcurrencyOutOfRange &&
        !isRpmOutOfRange &&
        !isTimeoutOutOfRange &&
        !isTempOutOfRange &&
        !isMaxTokensOutOfRange

    val effectiveAlias = remember(seed, connection) {
        seed?.apiKeyAlias?.takeIf { sameConnection && it.isNotBlank() }
            ?: "key_custom_${java.util.UUID.randomUUID()}"
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = HuangguoColors.MangoGold,
        unfocusedBorderColor = HuangguoColors.BorderSubtle,
        focusedTextColor = HuangguoColors.TextPrimary,
        unfocusedTextColor = HuangguoColors.TextPrimary,
        cursorColor = HuangguoColors.MangoGold
    )

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .imePadding()
                .navigationBarsPadding()
                .heightIn(max = 720.dp),
            shape = RoundedCornerShape(20.dp),
            color = HuangguoColors.SurfaceCard,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isEditing) "编辑模型配置" else "添加服务商 / 模型",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss, enabled = !saving) {
                        Text("关闭", color = HuangguoColors.TextMuted)
                    }
                }
                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                // Scrollable Body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!isEditing) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "快捷套用厂商预设",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                AgentProviderCatalog.PRESETS.forEach { preset ->
                                    Surface(
                                        onClick = {
                                            providerKind = preset.providerKind
                                            baseUrl = preset.defaultBaseUrl
                                            modelName = preset.recommendedModel
                                            name = "${preset.shortLabel} · ${preset.recommendedModel}"
                                            thinkingEnabled = preset.defaultThinkingEnabled
                                            thinkingEffort = preset.defaultThinkingEffort
                                            probeResult = null
                                        },
                                        shape = RoundedCornerShape(14.dp),
                                        color = HuangguoColors.InsetSurface,
                                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                                    ) {
                                        Text(
                                            text = preset.shortLabel,
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 11.5.sp,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("配置名称（如：Claude Sonnet 总控）") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Provider Kind Dropdown
                    Box(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = providerKind.label,
                            onValueChange = {},
                            readOnly = true,
                            label = { Text("协议 / 服务商类型") },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = HuangguoColors.TextSecondary
                                )
                            },
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .clickable { providerMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = providerMenuExpanded,
                            onDismissRequest = { providerMenuExpanded = false },
                            modifier = Modifier.background(HuangguoColors.SurfaceCard)
                        ) {
                            availableKinds.forEach { kind ->
                                DropdownMenuItem(
                                    text = { Text(kind.label, color = HuangguoColors.TextPrimary) },
                                    onClick = {
                                        providerKind = kind
                                        providerMenuExpanded = false
                                        if (kind == AgentProviderKind.LOCAL_BUILTIN) {
                                            baseUrl = ""
                                            if (modelName.isBlank()) modelName = "local-demo-engine"
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (providerKind == AgentProviderKind.CLOUD_TTS) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Fish Speech / OpenAudio 协议", modifier = Modifier.weight(1f))
                            Switch(checked = voiceProvider == TtsProviderType.FISH_SPEECH,
                                onCheckedChange = { voiceProvider = if (it) TtsProviderType.FISH_SPEECH else TtsProviderType.OPENAI_COMPAT_TTS })
                        }
                    }
                    if (providerKind !in availableKinds) Text("当前地址与已绑定槽位不兼容", color = HuangguoColors.CrimsonHot)
                    if (requiresApiKey) {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            label = { Text("Base URL（如 https://api.openai.com/v1）") },
                            singleLine = true,
                            isError = isBaseUrlInvalid,
                            supportingText = if (isBaseUrlInvalid) {
                                { Text("须以 http:// 或 https:// 开头", color = HuangguoColors.CrimsonHot) }
                            } else null,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (sameConnection && siblings.isNotEmpty()) {
                            Text("修改或清除密钥将在保存后影响共享模型：${siblings.joinToString("、")}", color = HuangguoColors.WarningInk)
                        } else if (seedHasKey && !sameConnection) {
                            Text("连接已经改变，请重新填写此连接的密钥。", color = HuangguoColors.WarningInk)
                        }
                        if (clearedExistingKey) Text("保存后将清除密钥", color = HuangguoColors.WarningInk)
                        OutlinedTextField(
                            value = apiKeyInput,
                            onValueChange = {
                                apiKeyInput = it
                                if (it.isNotBlank()) clearedExistingKey = false
                            },
                            label = {
                                Text(
                                    if (hasStoredKey && !clearedExistingKey) {
                                        "API Key（已加密保存，留空则沿用现密钥）"
                                    } else {
                                        "API Key"
                                    }
                                )
                            },
                            singleLine = true,
                            visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(onClick = { showApiKey = !showApiKey }) {
                                        Text(
                                            text = if (showApiKey) "隐藏" else "显示",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 12.sp
                                        )
                                    }
                                    if (hasStoredKey && !clearedExistingKey) {
                                        TextButton(
                                            onClick = {
                                                clearedExistingKey = true
                                                apiKeyInput = ""
                                            }
                                        ) {
                                            Text("清除", color = HuangguoColors.CrimsonHot, fontSize = 12.sp)
                                        }
                                    }
                                }
                            },
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Probe & Fetch Models Row
                    if (onProbeProvider != null && requiresApiKey) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (isProbing) return@OutlinedButton
                                    isProbing = true
                                    val rawKey = apiKeyInput.trim().takeIf { it.isNotEmpty() }
                                    val fallback = if (hasStoredKey && !clearedExistingKey) effectiveAlias else null
                                    val kind = providerKind
                                    scope.launch {
                                        probeResult = runCatchingCancellable {
                                            onProbeProvider(kind, trimmedBaseUrl, rawKey, fallback)
                                        }.getOrElse { err ->
                                            AgentProviderProbeResult(ok = false, message = "检测失败，请检查连接及密钥")
                                        }
                                        isProbing = false
                                    }
                                },
                                enabled = !isProbing && trimmedBaseUrl.isNotBlank() && !isBaseUrlInvalid,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                            ) {
                                if (isProbing) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = HuangguoColors.MangoGold
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        tint = HuangguoColors.MangoGold,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isProbing) "测通中…" else "测试连接并拉取模型",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.5.sp
                                )
                            }
                        }

                        val currentProbe = probeResult
                        if (currentProbe != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (currentProbe.ok) HuangguoColors.SuccessSoftBg else HuangguoColors.ErrorSoftBg
                                    )
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = currentProbe.message,
                                    color = if (currentProbe.ok) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                                if (currentProbe.models.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        currentProbe.models.take(16).forEach { candidate ->
                                            val chosen = modelName.trim() == candidate
                                            Surface(
                                                onClick = {
                                                    modelName = candidate
                                                    if (name.isBlank() || name.endsWith("· 新模型")) {
                                                        name = "${providerKind.label} · $candidate"
                                                    }
                                                },
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (chosen) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard,
                                                border = BorderStroke(
                                                    1.dp,
                                                    if (chosen) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
                                                )
                                            ) {
                                                Text(
                                                    text = candidate,
                                                    color = if (chosen) Color.White else HuangguoColors.TextPrimary,
                                                    fontSize = 11.sp,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("模型 ID（如 gpt-5 / claude-sonnet-4-5 / gemini-2.5-pro）") },
                        singleLine = true,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Thinking Mode switch + Low / Medium / High / Max selector
                    if (supportsThinking) {
                        ThinkingModeControlPanel(
                            enabled = thinkingEnabled,
                            effort = thinkingEffort,
                            onToggleEnabled = { thinkingEnabled = it },
                            onSelectEffort = {
                                thinkingEnabled = true
                                thinkingEffort = it
                            }
                        )
                    }

                    // Collapsible Advanced Tuning
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InsetSurface)
                            .clickable { showAdvanced = !showAdvanced }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "高级参数（并发 / RPM / 超时 / 温度 / Max Tokens）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = if (showAdvanced) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = null,
                            tint = HuangguoColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    AnimatedVisibility(visible = showAdvanced) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = maxConcurrencyText,
                                    onValueChange = { maxConcurrencyText = it },
                                    label = { Text("最大并发 (1-8)") },
                                    singleLine = true,
                                    isError = isConcurrencyOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = rpmLimitText,
                                    onValueChange = { rpmLimitText = it },
                                    label = { Text("RPM (1-600)") },
                                    singleLine = true,
                                    isError = isRpmOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = timeoutSecText,
                                    onValueChange = { timeoutSecText = it },
                                    label = { Text("超时秒数 (15-600)") },
                                    singleLine = true,
                                    isError = isTimeoutOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = temperatureText,
                                    onValueChange = { temperatureText = it },
                                    label = { Text("温度 (0.0-2.0)") },
                                    singleLine = true,
                                    isError = isTempOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            OutlinedTextField(
                                value = maxTokensText,
                                onValueChange = { maxTokensText = it },
                                label = { Text("Max Tokens (256-131072)") },
                                singleLine = true,
                                isError = isMaxTokensOutOfRange,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = fieldColors,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                // Footer Buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss, enabled = !saving) {
                        Text("取消", color = HuangguoColors.TextSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            val finalId = initialProfile?.id
                                ?: templateProfile?.id
                                ?: "profile_${java.util.UUID.randomUUID()}"
                            val finalAlias = if (requiresApiKey) effectiveAlias else ""
                            val updatedProfile = AgentModelProfile(
                                id = finalId,
                                name = name.trim(),
                                providerKind = providerKind,
                                baseUrl = if (requiresApiKey) trimmedBaseUrl else "",
                                modelName = modelName.trim(),
                                apiKeyAlias = finalAlias,
                                maxConcurrency = (parsedConcurrency ?: 2).coerceIn(1, 8),
                                rpmLimit = (parsedRpm ?: 30).coerceIn(1, 600),
                                timeoutSec = (parsedTimeout ?: 120).coerceIn(15, 600),
                                temperature = (parsedTemp ?: 0.2).coerceIn(0.0, 2.0),
                                maxTokens = (parsedMaxTokens ?: 8192).coerceIn(256, 131072),
                                voiceProvider = voiceProvider.takeIf { providerKind == AgentProviderKind.CLOUD_TTS },
                                thinkingEnabled = supportsThinking && thinkingEnabled,
                                thinkingEffort = thinkingEffort
                            )
                            val keyToSave = when {
                                !requiresApiKey -> null
                                apiKeyInput.isNotBlank() -> apiKeyInput.trim()
                                clearedExistingKey -> ""
                                else -> null
                            }
                            onConfirm(updatedProfile, keyToSave)
                        },
                        enabled = canSave,
                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                    ) {
                        Text("保存配置", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
