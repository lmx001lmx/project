package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.LanOnlyCleartextInterceptor
import com.huangguo.drama.ui.components.CompactAdvancedToggleRow
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.StudioTierHeader
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import java.util.UUID

private val BudgetCapOptions: List<Pair<String, Double>> = listOf(
    "¥50" to 50.0,
    "¥200" to 200.0,
    "¥500" to 500.0,
    "¥1000" to 1000.0,
    "¥2000" to 2000.0,
    "不限" to 0.0
)

@Composable
fun AgentModelSettingsScreen(
    registryState: AgentModelRegistryState,
    approvalPolicy: AgentApprovalPolicy,
    onBack: () -> Unit,
    onSaveProfile: (AgentModelProfile, String?) -> Unit,
    onDeleteProfile: (String) -> Unit,
    onAssignSlot: (AgentModelSlot, String) -> Unit,
    onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    modifier: Modifier = Modifier,
    configuredKeyAliases: Set<String> = emptySet(),
    onClearApiKey: (String) -> Unit = {}
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var editingProfile by remember { mutableStateOf<AgentModelProfile?>(null) }
    var isAddingNewProfile by remember { mutableStateOf(false) }
    var pendingDeleteProfile by remember { mutableStateOf<AgentModelProfile?>(null) }

    val profileById = remember(registryState.profiles) {
        registryState.profiles.associateBy { it.id }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.SurfaceCard)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = HuangguoColors.TextPrimary
                        )
                    }
                    Text(
                        text = "模型与导演设置",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Scheme A Dual-Tab bar: 场景分配 | 模型库
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.SurfaceElevated)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tabs = listOf(
                        "场景分配",
                        "模型库 (${registryState.profiles.size})"
                    )
                    tabs.forEachIndexed { index, label ->
                        val active = selectedTab == index
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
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
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
            }
        },
        floatingActionButton = {
            if (selectedTab == 1) {
                ExtendedFloatingActionButton(
                    onClick = {
                        editingProfile = null
                        isAddingNewProfile = true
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
                        text = "添加模型",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    ) { innerPadding ->
        if (selectedTab == 0) {
            SlotAssignmentTabContent(
                registryState = registryState,
                profileById = profileById,
                configuredKeyAliases = configuredKeyAliases,
                approvalPolicy = approvalPolicy,
                onAssignSlot = onAssignSlot,
                onUpdateApprovalPolicy = onUpdateApprovalPolicy,
                onJumpToLibrary = { selectedTab = 1 },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        } else {
            ModelLibraryTabContent(
                registryState = registryState,
                configuredKeyAliases = configuredKeyAliases,
                onEditProfile = { profile ->
                    editingProfile = profile
                    isAddingNewProfile = false
                },
                onRequestDeleteProfile = { profile ->
                    pendingDeleteProfile = profile
                },
                onAddNewProfile = {
                    editingProfile = null
                    isAddingNewProfile = true
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            )
        }
    }

    if (isAddingNewProfile || editingProfile != null) {
        val currentEditing = editingProfile
        val hasStoredKey = currentEditing != null &&
            currentEditing.requiresApiKey &&
            currentEditing.apiKeyAlias in configuredKeyAliases
        AgentModelProfileEditorDialog(
            initialProfile = currentEditing,
            boundSlots = registryState.assignments.filterValues { it == currentEditing?.id }.keys,
            hasStoredKey = hasStoredKey,
            onClearApiKey = currentEditing?.apiKeyAlias?.takeIf { it.isNotBlank() }?.let { alias ->
                { onClearApiKey(alias) }
            },
            onDismiss = {
                isAddingNewProfile = false
                editingProfile = null
            },
            onSave = { profile, rawApiKey ->
                onSaveProfile(profile, rawApiKey)
                isAddingNewProfile = false
                editingProfile = null
            }
        )
    }

    val targetToDelete = pendingDeleteProfile
    if (targetToDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "删除模型配置",
                    color = HuangguoColors.TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
            },
            text = {
                Text(
                    text = "确定要删除「${targetToDelete.name}」吗？已绑定该模型的槽位需要重新分配。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteProfile(targetToDelete.id)
                        pendingDeleteProfile = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlotAssignmentTabContent(
    registryState: AgentModelRegistryState,
    profileById: Map<String, AgentModelProfile>,
    configuredKeyAliases: Set<String>,
    approvalPolicy: AgentApprovalPolicy,
    onAssignSlot: (AgentModelSlot, String) -> Unit,
    onUpdateApprovalPolicy: (AgentApprovalPolicy) -> Unit,
    onJumpToLibrary: () -> Unit,
    modifier: Modifier = Modifier
) {
    val readySlotCount = remember(registryState, profileById, configuredKeyAliases) {
        AgentModelSlot.entries.count { slot ->
            val profile = registryState.assignments[slot]?.let { profileById[it] }
            profile != null && profile.readyFor(slot, configuredKeyAliases)
        }
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "header_approval_policy") {
            StudioTierHeader(
                title = "自动化审批策略",
                subtitle = "控制总导演在关键节点是否暂停等待人工确认",
                badge = "双闸门保护"
            )
        }

        item(key = "card_approval_policy") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ApprovalSwitchRow(
                    title = "角色定妆照生成后暂停确认",
                    subtitle = "生成主角定妆照后暂停，满意后再全自动出片",
                    checked = approvalPolicy.pauseAfterCharacterPortraits,
                    onCheckedChange = { checked ->
                        onUpdateApprovalPolicy(
                            approvalPolicy.copy(pauseAfterCharacterPortraits = checked)
                        )
                    }
                )

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                ApprovalSwitchRow(
                    title = "预算触达上限时暂停确认",
                    subtitle = "累计估算成本达到阈值时立即暂停，避免超支",
                    checked = approvalPolicy.pauseOnBudgetLimit,
                    onCheckedChange = { checked ->
                        onUpdateApprovalPolicy(
                            approvalPolicy.copy(pauseOnBudgetLimit = checked)
                        )
                    }
                )

                if (approvalPolicy.pauseOnBudgetLimit) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BudgetCapOptions.forEach { (label, capValue) ->
                            val isSelected = if (capValue == 0.0) {
                                approvalPolicy.budgetCapCny <= 0.0
                            } else {
                                kotlin.math.abs(approvalPolicy.budgetCapCny - capValue) < 0.01
                            }
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (isSelected) HuangguoColors.MangoGold else HuangguoColors.InsetSurface
                                    )
                                    .border(
                                        1.dp,
                                        if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable {
                                        onUpdateApprovalPolicy(
                                            approvalPolicy.copy(budgetCapCny = capValue)
                                        )
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (isSelected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                ApprovalSwitchRow(
                    title = "每章分镜完成后暂停确认",
                    subtitle = "默认关闭，开启后每完成一章分镜即暂停审核",
                    checked = approvalPolicy.pauseAfterChapterStoryboard,
                    onCheckedChange = { checked ->
                        onUpdateApprovalPolicy(
                            approvalPolicy.copy(pauseAfterChapterStoryboard = checked)
                        )
                    }
                )
            }
        }

        item(key = "header_model_slots") {
            Spacer(modifier = Modifier.height(4.dp))
            StudioTierHeader(
                title = "6 个专业模型槽位",
                subtitle = "仅用于 Agent 工具，不覆盖工作台。编剧仅支持 OpenAI 兼容 /chat/completions，原生 Claude、Gemini 可用于导演或视觉。",
                badge = "$readySlotCount/${AgentModelSlot.entries.size} 已就绪"
            )
        }

        items(AgentModelSlot.entries, key = { it.name }) { slot ->
            val assignedId = registryState.assignments[slot]
            val assignedProfile = assignedId?.let { profileById[it] }
            SlotAssignmentCard(
                slot = slot,
                assignedProfile = assignedProfile,
                configuredKeyAliases = configuredKeyAliases,
                allProfiles = registryState.profiles.filter { it.supportsSlot(slot) },
                onSelectProfile = { profileId -> onAssignSlot(slot, profileId) },
                onJumpToLibrary = onJumpToLibrary
            )
        }

        item(key = "slot_bottom_spacer") {
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun ApprovalSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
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
                fontSize = 11.5.sp,
                lineHeight = 16.sp
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = HuangguoColors.MangoGold,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = HuangguoColors.BorderSubtle
            )
        )
    }
}

private fun AgentModelProfile.readyFor(slot: AgentModelSlot, aliases: Set<String>): Boolean =
    supportsSlot(slot) && (!requiresApiKey || apiKeyAlias in aliases ||
        (slot == AgentModelSlot.VOICE && voiceProvider == TtsProviderType.FISH_SPEECH &&
            LanOnlyCleartextInterceptor.isLanOrLocalUrl(baseUrl)))

@Composable
private fun SlotAssignmentCard(
    slot: AgentModelSlot,
    assignedProfile: AgentModelProfile?,
    configuredKeyAliases: Set<String>,
    allProfiles: List<AgentModelProfile>,
    onSelectProfile: (String) -> Unit,
    onJumpToLibrary: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = slot.label,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                if (slot.subtitle.isNotBlank()) {
                    Text(
                        text = slot.subtitle,
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (assignedProfile != null) {
                val isSlotReady = assignedProfile.readyFor(slot, configuredKeyAliases)
                Text(
                    text = when {
                        !assignedProfile.supportsSlot(slot) -> "协议不兼容"
                        !isSlotReady -> "未配置密钥"
                        assignedProfile.voiceProvider == TtsProviderType.FISH_SPEECH -> "Fish Speech"
                        else -> assignedProfile.providerKind.label
                    },
                    color = if (isSlotReady) HuangguoColors.MangoGold else HuangguoColors.WarningInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isSlotReady) HuangguoColors.AccentSoftBg else HuangguoColors.WarningSoftBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .clickable {
                        if (allProfiles.isEmpty()) {
                            onJumpToLibrary()
                        } else {
                            menuExpanded = true
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = assignedProfile?.name ?: "点击选择模型配置",
                        color = if (assignedProfile != null) {
                            HuangguoColors.TextPrimary
                        } else {
                            HuangguoColors.TextMuted
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (assignedProfile != null) {
                        Text(
                            text = "${assignedProfile.modelName} · 并发 ${assignedProfile.maxConcurrency} · ${assignedProfile.rpmLimit} RPM",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Rounded.ArrowDropDown,
                    contentDescription = "选择模型",
                    tint = HuangguoColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = HuangguoColors.SurfaceCard
            ) {
                allProfiles.forEach { profile ->
                    val selected = profile.id == assignedProfile?.id
                    DropdownMenuItem(
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = profile.name,
                                    color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                )
                                Text(
                                    text = "${profile.providerKind.label} · ${profile.modelName}",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = HuangguoColors.MangoGold,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        } else {
                            null
                        },
                        onClick = {
                            onSelectProfile(profile.id)
                            menuExpanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ModelLibraryTabContent(
    registryState: AgentModelRegistryState,
    configuredKeyAliases: Set<String>,
    onEditProfile: (AgentModelProfile) -> Unit,
    onRequestDeleteProfile: (AgentModelProfile) -> Unit,
    onAddNewProfile: () -> Unit,
    modifier: Modifier = Modifier
) {
    val slotsByProfileId = remember(registryState.assignments) {
        val map = mutableMapOf<String, MutableList<AgentModelSlot>>()
        registryState.assignments.forEach { (slot, profileId) ->
            map.getOrPut(profileId) { mutableListOf() }.add(slot)
        }
        map
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 92.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "header_model_library") {
            StudioTierHeader(
                title = "模型配置库",
                subtitle = "统一管理多厂商 API、并发数与速率限制，供 6 个槽位自由绑定"
            )
        }

        if (registryState.profiles.isEmpty()) {
            item(key = "empty_library") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = HuangguoIcons.CloudQueue,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(32.dp)
                    )
                    Text(
                        text = "模型库暂无配置",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "添加一个或多个 LLM / 生图 / 视频 / 配音模型配置，即可在场景分配中绑定。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                    Button(
                        onClick = onAddNewProfile,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        )
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("添加第一个模型")
                    }
                }
            }
        } else {
            items(registryState.profiles, key = { it.id }) { profile ->
                val assignedSlots = slotsByProfileId[profile.id].orEmpty()
                ModelProfileLibraryCard(
                    profile = profile,
                    assignedSlots = assignedSlots,
                    isKeyConfigured = !profile.requiresApiKey || profile.apiKeyAlias in configuredKeyAliases,
                    onEdit = { onEditProfile(profile) },
                    onDelete = { onRequestDeleteProfile(profile) }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelProfileLibraryCard(
    profile: AgentModelProfile,
    assignedSlots: List<AgentModelSlot>,
    isKeyConfigured: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(onClick = onEdit)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = profile.name,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = profile.providerKind.label,
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = profile.modelName,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(onClick = onEdit, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "编辑模型",
                    tint = HuangguoColors.TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "删除模型",
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (profile.baseUrl.isNotBlank()) {
            Text(
                text = profile.baseUrl,
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val keyBadgeLabel = when {
                !profile.requiresApiKey -> "免密钥"
                isKeyConfigured -> "已配置密钥"
                else -> "未配置密钥"
            }
            val keyBadgeBg = if (isKeyConfigured) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
            val keyBadgeFg = if (isKeyConfigured) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk
            Text(
                text = keyBadgeLabel,
                color = keyBadgeFg,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(keyBadgeBg)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            )
            LibraryStatPill("并发 ${profile.maxConcurrency}")
            LibraryStatPill("${profile.rpmLimit} RPM")
            LibraryStatPill("超时 ${profile.timeoutSec}s")
            if (assignedSlots.isNotEmpty()) {
                val slotNames = assignedSlots.joinToString("、") { it.label }
                Text(
                    text = "已分配：$slotNames",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.SuccessSoftBg)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                )
            }
        }
    }
}

@Composable
private fun LibraryStatPill(text: String) {
    Text(
        text = text,
        color = HuangguoColors.TextSecondary,
        fontSize = 11.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
private fun AgentModelProfileEditorDialog(
    initialProfile: AgentModelProfile?,
    boundSlots: Set<AgentModelSlot>,
    hasStoredKey: Boolean,
    onClearApiKey: (() -> Unit)?,
    onDismiss: () -> Unit,
    onSave: (AgentModelProfile, String?) -> Unit
) {
    val isEditing = initialProfile != null
    var keyClearedInDialog by remember(initialProfile) { mutableStateOf(false) }
    var name by remember(initialProfile) { mutableStateOf(initialProfile?.name.orEmpty()) }
    var providerKind by remember(initialProfile) {
        mutableStateOf(initialProfile?.providerKind ?: AgentProviderKind.OPENAI_COMPATIBLE)
    }
    var baseUrl by remember(initialProfile) { mutableStateOf(initialProfile?.baseUrl.orEmpty()) }
    var fishSpeech by remember(initialProfile) {
        mutableStateOf(initialProfile?.voiceProvider == TtsProviderType.FISH_SPEECH ||
            (initialProfile?.voiceProvider == null && baseUrl.contains("fish.audio", ignoreCase = true)))
    }
    var modelName by remember(initialProfile) { mutableStateOf(initialProfile?.modelName.orEmpty()) }
    var apiKey by remember(initialProfile) { mutableStateOf("") }
    var showApiKey by remember { mutableStateOf(false) }
    var maxConcurrencyText by remember(initialProfile) {
        mutableStateOf((initialProfile?.maxConcurrency ?: 2).toString())
    }
    var rpmLimitText by remember(initialProfile) {
        mutableStateOf((initialProfile?.rpmLimit ?: 30).toString())
    }
    var timeoutSecText by remember(initialProfile) {
        mutableStateOf((initialProfile?.timeoutSec ?: 120).toString())
    }
    var temperatureText by remember(initialProfile) {
        mutableStateOf(
            String.format(Locale.US, "%.2f", initialProfile?.temperature ?: 0.2)
        )
    }
    var maxTokensText by remember(initialProfile) {
        mutableStateOf((initialProfile?.maxTokens ?: 8192).toString())
    }
    var providerMenuExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }

    val requiresBaseUrl = providerKind != AgentProviderKind.LOCAL_BUILTIN
    val isBaseUrlInvalid = requiresBaseUrl && baseUrl.isBlank()
    val concurrencyParsed = maxConcurrencyText.toIntOrNull()
    val isConcurrencyOutOfRange = maxConcurrencyText.isNotBlank() &&
        (concurrencyParsed == null || concurrencyParsed !in 1..32)
    val rpmParsed = rpmLimitText.toIntOrNull()
    val isRpmOutOfRange = rpmLimitText.isNotBlank() &&
        (rpmParsed == null || rpmParsed !in 1..6000)
    val timeoutParsed = timeoutSecText.toIntOrNull()
    val isTimeoutOutOfRange = timeoutSecText.isNotBlank() &&
        (timeoutParsed == null || timeoutParsed !in 10..1800)
    val tempParsed = temperatureText.toDoubleOrNull()
    val isTempOutOfRange = temperatureText.isNotBlank() &&
        (tempParsed == null || tempParsed < 0.0 || tempParsed > 2.0)
    val maxTokensParsed = maxTokensText.toIntOrNull()
    val isMaxTokensOutOfRange = maxTokensText.isNotBlank() &&
        (maxTokensParsed == null || maxTokensParsed !in 256..262144)

    val effectiveHasStoredKey = hasStoredKey && !keyClearedInDialog
    val incompatibleSlots = initialProfile?.copy(providerKind = providerKind, baseUrl = baseUrl.trim())
        ?.let { profile -> boundSlots.filterNot { profile.supportsSlot(it) } }.orEmpty()
    val canSave = name.isNotBlank() && modelName.isNotBlank() && !isBaseUrlInvalid && incompatibleSlots.isEmpty()
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = HuangguoColors.MangoGold,
        unfocusedBorderColor = HuangguoColors.BorderSubtle,
        focusedContainerColor = HuangguoColors.SurfaceCard,
        unfocusedContainerColor = HuangguoColors.InsetSurface,
        focusedTextColor = HuangguoColors.TextPrimary,
        unfocusedTextColor = HuangguoColors.TextPrimary
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp),
            shape = RoundedCornerShape(20.dp),
            color = HuangguoColors.SurfaceCard,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Dialog header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isEditing) "编辑模型配置" else "添加模型配置",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }
                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                // Form body
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("配置名称") },
                        placeholder = { Text("例如：Gemini 2.5 Pro 总导演") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Provider selector
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "服务商类型",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Box(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                    .clickable { providerMenuExpanded = true }
                                    .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = providerKind.label,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.weight(1f)
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = "选择服务商",
                                    tint = HuangguoColors.TextSecondary
                                )
                            }
                            DropdownMenu(
                                expanded = providerMenuExpanded,
                                onDismissRequest = { providerMenuExpanded = false },
                                containerColor = HuangguoColors.SurfaceCard
                            ) {
                                AgentProviderKind.entries.forEach { kind ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = kind.label,
                                                color = if (kind == providerKind) {
                                                    HuangguoColors.MangoGold
                                                } else {
                                                    HuangguoColors.TextPrimary
                                                },
                                                fontWeight = if (kind == providerKind) {
                                                    FontWeight.SemiBold
                                                } else {
                                                    FontWeight.Normal
                                                }
                                            )
                                        },
                                        onClick = {
                                            providerKind = kind
                                            providerMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    if (providerKind == AgentProviderKind.CLOUD_TTS) {
                        ApprovalSwitchRow(
                            title = "Fish Speech 协议",
                            subtitle = "含自建 Fish 服务；关闭时使用 OpenAI 兼容 TTS",
                            checked = fishSpeech,
                            onCheckedChange = { fishSpeech = it }
                        )
                    }
                    if (incompatibleSlots.isNotEmpty()) {
                        Text("协议不兼容，请先更换以下槽位的绑定：${incompatibleSlots.joinToString { it.label }}",
                            color = HuangguoColors.ErrorInk, fontSize = 12.sp)
                    }
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text(if (requiresBaseUrl) "Base URL *" else "Base URL（可选）") },
                        placeholder = { Text("https://api.openai.com/v1（本地内置可留空）") },
                        isError = isBaseUrlInvalid,
                        supportingText = if (isBaseUrlInvalid) {
                            {
                                Text(
                                    text = "非本地内置服务商需填写有效的 Base URL",
                                    color = HuangguoColors.ErrorInk,
                                    fontSize = 11.sp
                                )
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("模型名称 (Model ID)") },
                        placeholder = { Text("例如：gemini-2.5-pro / kling-v2 / wanx2.1") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "密钥状态",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        val statusLabel = when {
                            providerKind == AgentProviderKind.LOCAL_BUILTIN -> "本地免密钥"
                            effectiveHasStoredKey -> "已配置密钥"
                            else -> "未配置密钥"
                        }
                        val statusReady = providerKind == AgentProviderKind.LOCAL_BUILTIN || effectiveHasStoredKey
                        Text(
                            text = statusLabel,
                            color = if (statusReady) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    if (statusReady) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
                                )
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (isEditing &&
                            providerKind != AgentProviderKind.LOCAL_BUILTIN &&
                            effectiveHasStoredKey &&
                            onClearApiKey != null
                        ) {
                            TextButton(
                                onClick = {
                                    onClearApiKey()
                                    keyClearedInDialog = true
                                    apiKey = ""
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "清除密钥",
                                    color = HuangguoColors.CrimsonHot,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = { Text("API Key") },
                        placeholder = {
                            Text(
                                if (isEditing && effectiveHasStoredKey) {
                                    "留空则保留已加密保存的密钥"
                                } else {
                                    "输入 API Key（本地加密存储）"
                                }
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (showApiKey) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            IconButton(onClick = { showApiKey = !showApiKey }) {
                                Icon(
                                    imageVector = if (showApiKey) {
                                        HuangguoIcons.VisibilityOff
                                    } else {
                                        HuangguoIcons.Visibility
                                    },
                                    contentDescription = if (showApiKey) "隐藏密钥" else "显示密钥",
                                    tint = HuangguoColors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // 2-column Concurrency & RPM inputs
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = maxConcurrencyText,
                            onValueChange = { input ->
                                maxConcurrencyText = input.filter { it.isDigit() }.take(3)
                            },
                            label = { Text("最大并发") },
                            isError = isConcurrencyOutOfRange,
                            supportingText = if (isConcurrencyOutOfRange) {
                                { Text("范围 1–32", color = HuangguoColors.ErrorInk, fontSize = 10.5.sp) }
                            } else {
                                null
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = rpmLimitText,
                            onValueChange = { input ->
                                rpmLimitText = input.filter { it.isDigit() }.take(5)
                            },
                            label = { Text("RPM 限速") },
                            isError = isRpmOutOfRange,
                            supportingText = if (isRpmOutOfRange) {
                                { Text("范围 1–6000", color = HuangguoColors.ErrorInk, fontSize = 10.5.sp) }
                            } else {
                                null
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(12.dp),
                            colors = fieldColors,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Collapsible advanced low-frequency parameters
                    CompactAdvancedToggleRow(
                        label = "高级低频参数",
                        expanded = advancedExpanded,
                        onToggle = { advancedExpanded = !advancedExpanded },
                        badgeText = "超时 / 温度 / Tokens"
                    )

                    if (advancedExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = timeoutSecText,
                                onValueChange = { input ->
                                    timeoutSecText = input.filter { it.isDigit() }.take(4)
                                },
                                label = { Text("请求超时 (秒)") },
                                isError = isTimeoutOutOfRange,
                                supportingText = if (isTimeoutOutOfRange) {
                                    { Text("范围 10–1800 秒", color = HuangguoColors.ErrorInk, fontSize = 10.5.sp) }
                                } else {
                                    null
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                shape = RoundedCornerShape(10.dp),
                                colors = fieldColors,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = temperatureText,
                                    onValueChange = { input ->
                                        temperatureText = input.filter { it.isDigit() || it == '.' }.take(5)
                                    },
                                    label = { Text("Temperature") },
                                    isError = isTempOutOfRange,
                                    supportingText = if (isTempOutOfRange) {
                                        { Text("范围 0.0–2.0", color = HuangguoColors.ErrorInk, fontSize = 10.5.sp) }
                                    } else {
                                        null
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = maxTokensText,
                                    onValueChange = { input ->
                                        maxTokensText = input.filter { it.isDigit() }.take(7)
                                    },
                                    label = { Text("Max Tokens") },
                                    isError = isMaxTokensOutOfRange,
                                    supportingText = if (isMaxTokensOutOfRange) {
                                        { Text("范围 256–262144", color = HuangguoColors.ErrorInk, fontSize = 10.5.sp) }
                                    } else {
                                        null
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    shape = RoundedCornerShape(10.dp),
                                    colors = fieldColors,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                // Footer buttons
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("取消", color = HuangguoColors.TextSecondary)
                    }
                    Button(
                        onClick = {
                            val profileId = initialProfile?.id
                                ?: "profile_${UUID.randomUUID().toString().take(8)}"
                            val alias = initialProfile?.apiKeyAlias?.ifBlank { "key_$profileId" }
                                ?: "key_$profileId"
                            val updatedProfile = AgentModelProfile(
                                id = profileId,
                                name = name.trim(),
                                providerKind = providerKind,
                                voiceProvider = when {
                                    providerKind != AgentProviderKind.CLOUD_TTS -> null
                                    fishSpeech -> TtsProviderType.FISH_SPEECH
                                    else -> TtsProviderType.OPENAI_COMPAT_TTS
                                },
                                baseUrl = baseUrl.trim(),
                                modelName = modelName.trim(),
                                apiKeyAlias = alias,
                                maxConcurrency = (maxConcurrencyText.toIntOrNull() ?: 2).coerceIn(1, 32),
                                rpmLimit = (rpmLimitText.toIntOrNull() ?: 30).coerceIn(1, 6000),
                                timeoutSec = (timeoutSecText.toIntOrNull() ?: 120).coerceIn(10, 1800),
                                temperature = (temperatureText.toDoubleOrNull() ?: 0.2).coerceIn(0.0, 2.0),
                                maxTokens = (maxTokensText.toIntOrNull() ?: 8192).coerceIn(256, 262144)
                            )
                            val rawKey = apiKey.trim().takeIf { it.isNotEmpty() }
                            onSave(updatedProfile, rawKey)
                        },
                        enabled = canSave,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("保存配置", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
