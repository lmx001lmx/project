package com.huangguo.drama.ui.agent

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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelRegistryState
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderCatalog
import com.huangguo.drama.agent.AgentProviderConnectionGroup
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentProviderProbeResult
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderConnectionsTabContent(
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
    val probeResults = remember(savedRevision, connectionGroups) { mutableStateMapOf<String, AgentProviderProbeResult>() }
    val probingKeys = remember(savedRevision, connectionGroups) { mutableStateMapOf<String, Boolean>() }
    val probeJobs = remember(savedRevision, connectionGroups) { mutableMapOf<String, Job>() }
    DisposableEffect(probeJobs) {
        onDispose { probeJobs.values.forEach { it.cancel() } }
    }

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
                        probeJobs[group.connectionKey] = scope.launch {
                            try {
                                val result = runCatchingCancellable {
                                    prober(group.providerKind, group.baseUrl, null, group.apiKeyAlias)
                                }.getOrElse { err ->
                                    AgentProviderProbeResult(ok = false, message = "检测失败，请检查连接及密钥")
                                }
                                probeResults[group.connectionKey] = result
                            } finally {
                                probingKeys[group.connectionKey] = false
                            }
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
                val keyReady = !group.requiresApiKey || group.hasStoredKey
                Text(
                    text = when {
                        group.providerKind == AgentProviderKind.COMFYUI && group.hasStoredKey -> "Token 已配置"
                        group.providerKind == AgentProviderKind.COMFYUI -> "免 Key（可选）"
                        !group.requiresApiKey -> "免 Key"
                        group.hasStoredKey -> "密钥已配置"
                        else -> "待填密钥"
                    },
                    color = if (keyReady) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (keyReady) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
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
