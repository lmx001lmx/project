package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderCatalog
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentProviderProbeResult
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

@Composable
fun AgentModelSettingsScreen(
    registryState: AgentModelRegistryState,
    onBack: () -> Unit,
    onSaveProfile: suspend (AgentModelProfile, String?) -> Result<Unit>,
    onDeleteProfile: suspend (String) -> Result<Unit>,
    onAssignSlot: suspend (AgentModelSlot, String) -> Result<Unit>,
    modifier: Modifier = Modifier,
    configuredKeyAliases: Set<String> = emptySet(),
    onProbeProvider: (suspend (AgentProviderKind, String, String?, String?) -> AgentProviderProbeResult)? = null,
    onOpenWorkbenchEngines: (() -> Unit)? = null
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val editorMemory: AgentModelEditorMemory = androidx.lifecycle.viewmodel.compose.viewModel()
    var editingProfile by rememberSaveable(saver = AgentModelProfileStateSaver) { mutableStateOf<AgentModelProfile?>(null) }
    var isCreatingNewProfile by rememberSaveable { mutableStateOf(false) }
    var draftTemplateProfile by rememberSaveable(saver = AgentModelProfileStateSaver) { mutableStateOf<AgentModelProfile?>(null) }
    var pendingDeleteProfile by rememberSaveable(saver = AgentModelProfileStateSaver) { mutableStateOf<AgentModelProfile?>(null) }

    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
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
                        text = "导演与模型分工",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (onOpenWorkbenchEngines != null) {
                        Surface(
                            onClick = onOpenWorkbenchEngines,
                            shape = RoundedCornerShape(12.dp),
                            color = HuangguoColors.SurfaceCard,
                            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                        ) {
                            Text(
                                text = "引擎与备份",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                            )
                        }
                    }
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
            seedProfile.providerKind != AgentProviderKind.LOCAL_BUILTIN &&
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
                editorMemory.clear()
                isCreatingNewProfile = false
                editingProfile = null
                draftTemplateProfile = null
            },
            onConfirm = { profile, newApiKey ->
                submit({ onSaveProfile(profile, newApiKey) }) {
                    editorMemory.clear()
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
