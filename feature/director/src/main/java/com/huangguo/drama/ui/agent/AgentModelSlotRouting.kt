package com.huangguo.drama.ui.agent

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.ui.theme.HuangguoColors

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
internal fun SlotRoutingTabContent(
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
