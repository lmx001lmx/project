package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.data.ProjectModelRoutingStore
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

const val ROUTING_STATUS_BADGE_TAG = "project_routing_status_badge"
const val ROUTING_DIALOG_SURFACE_TAG = "project_routing_dialog_surface"
const val ROUTING_SAVE_BUTTON_TAG = "project_routing_save_button"
const val ROUTING_CLEAR_BUTTON_TAG = "project_routing_clear_button"
const val ROUTING_CANCEL_BUTTON_TAG = "project_routing_cancel_button"
const val ROUTING_FOLLOW_GLOBAL_LABEL = "跟随全局默认"

private val DEFAULT_LLM_MODEL_PRESETS = listOf(
    "gemini-4-neon",
    "deepseek-chat",
    "deepseek-reasoner",
    "gpt-4o-mini",
    "claude-3-5-sonnet"
)

/**
 * 返回项目路由状态徽章显示文案。
 */
fun formatRoutingStatusLabel(config: ProjectModelRoutingConfig): String =
    if (config.hasComicOverride()) "独立模型路由" else "全局默认模型"

/**
 * 将已生效的项目级路由覆盖字段格式化为可读摘要列表。
 */
fun summarizeRoutingOverrides(config: ProjectModelRoutingConfig): List<String> {
    val items = mutableListOf<String>()
    config.imageProviderId.trim().takeIf { it.isNotEmpty() }?.let { id ->
        items += "生图服务: ${resolveImageProviderLabel(id)}"
    }
    config.imageModelName.trim().takeIf { it.isNotEmpty() }?.let { model ->
        items += "生图模型: $model"
    }
    config.llmModelName.trim().takeIf { it.isNotEmpty() }?.let { model ->
        items += "编剧 LLM: $model"
    }
    return items
}

/**
 * 校验路由配置是否误填了疑似明文 API Key / Token；命中时返回字段名称，否则返回 `null`。
 */
fun findSecretViolationField(config: ProjectModelRoutingConfig): String? {
    val fields = listOf(
        "扩展引擎" to config.videoProviderId,
        "扩展模型" to config.videoModelName,
        "输出分辨率" to config.videoResolution,
        "生图服务" to config.imageProviderId,
        "生图模型" to config.imageModelName,
        "编剧 LLM 模型" to config.llmModelName,
        "扩展语音配置" to config.ttsProviderType,
        "扩展渲染配置" to config.lipSyncProviderType
    )
    return fields.firstOrNull { (_, value) ->
        ProjectModelRoutingStore.containsLikelySecret(value)
    }?.first
}

fun resolveImageProviderLabel(providerId: String): String {
    val clean = providerId.trim()
    return ImageProviderType.entries.firstOrNull { it.id == clean }?.displayName
        ?: clean.ifBlank { ROUTING_FOLLOW_GLOBAL_LABEL }
}

/**
 * 工作室顶栏紧凑可点击徽章：展示当前项目是否启用独立模型路由。
 */
@Composable
fun ProjectRoutingStatusBadge(
    routingConfig: ProjectModelRoutingConfig,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCorrupted: Boolean = false
) {
    val hasOverride = routingConfig.hasComicOverride()
    val label = if (isCorrupted) "路由损坏" else formatRoutingStatusLabel(routingConfig)
    val bgColor = when {
        isCorrupted -> HuangguoColors.ErrorSoftBg
        hasOverride -> HuangguoColors.AccentSoftBg
        else -> HuangguoColors.SurfaceElevated
    }
    val borderColor = when {
        isCorrupted -> HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
        hasOverride -> HuangguoColors.MangoGold.copy(alpha = 0.4f)
        else -> HuangguoColors.BorderSubtle
    }
    val textColor = when {
        isCorrupted -> HuangguoColors.CrimsonHot
        hasOverride -> HuangguoColors.MangoGold
        else -> HuangguoColors.TextSecondary
    }
    val dotColor = when {
        isCorrupted -> HuangguoColors.CrimsonHot
        hasOverride -> HuangguoColors.MangoGold
        else -> HuangguoColors.TextMuted
    }

    Row(
        modifier = modifier
            .testTag(ROUTING_STATUS_BADGE_TAG)
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ImageProviderChoices(configuredId: String, selectedId: String, onSelect: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ChipButton(label = ROUTING_FOLLOW_GLOBAL_LABEL, selected = selectedId.isBlank()) { onSelect("") }
        ImageProviderType.entries.filter { it == ImageProviderType.LOCAL_KEYFRAME || it.id == configuredId }.forEach { provider ->
            ChipButton(label = provider.displayName, selected = selectedId == provider.id) { onSelect(provider.id) }
        }
    }
}

@Composable
fun ProjectModelRoutingDialog(
    projectTitle: String,
    currentConfig: ProjectModelRoutingConfig,
    configuredImageProviderId: String = "",
    onOpenModelCenter: (() -> Unit)? = null,
    globalDefaultLlmModel: String = "",
    globalDefaultImageModel: String = "",
    corruptionNotice: String? = null,
    onSaveRouting: (ProjectModelRoutingConfig) -> Unit,
    onClearRouting: () -> Unit,
    onDismiss: () -> Unit
) {
    var imageProviderId by remember(currentConfig) { mutableStateOf(currentConfig.imageProviderId.trim()) }
    var imageModelName by remember(currentConfig) { mutableStateOf(currentConfig.imageModelName) }
    var llmModelName by remember(currentConfig) { mutableStateOf(currentConfig.llmModelName) }
    val draftConfig = currentConfig.copy(
        imageProviderId = imageProviderId,
        imageModelName = if (imageProviderId == ImageProviderType.LOCAL_KEYFRAME.id) "" else imageModelName.trim(),
        llmModelName = llmModelName.trim()
    )

    val activeOverrides = remember(draftConfig) { summarizeRoutingOverrides(draftConfig) }
    val secretViolationField = remember(draftConfig) { findSecretViolationField(draftConfig) }
    val providerAvailable = imageProviderId.isBlank() || imageProviderId == ImageProviderType.LOCAL_KEYFRAME.id ||
        imageProviderId == configuredImageProviderId
    val imageModelPresets = listOfNotNull(globalDefaultImageModel.trim().ifEmpty { null },
        ImageProviderType.entries.firstOrNull { it.id == configuredImageProviderId }?.defaultModel,
        "gpt-image-2.6-sunburst".takeIf { configuredImageProviderId == ImageProviderType.OPENAI_COMPAT.id },
        "agnes-image-2.5-flash".takeIf { configuredImageProviderId == ImageProviderType.OPENAI_COMPAT.id }
    ).distinct()
    val llmModelPresets = remember(globalDefaultLlmModel) {
        buildList {
            globalDefaultLlmModel.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            DEFAULT_LLM_MODEL_PRESETS.forEach { preset ->
                if (preset !in this) add(preset)
            }
        }
    }

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .testTag(ROUTING_DIALOG_SURFACE_TAG)
                .fillMaxWidth()
                .imePadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header: project title + active override status
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "项目模型路由覆盖",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = projectTitle.trim().ifEmpty { "当前项目" },
                                color = HuangguoColors.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        val hasSavedOverride = currentConfig.hasComicOverride()
                        Text(
                            text = when {
                                !corruptionNotice.isNullOrBlank() -> "路由文件损坏"
                                hasSavedOverride -> "已启用独立路由"
                                else -> "全局默认模式"
                            },
                            color = when {
                                !corruptionNotice.isNullOrBlank() -> HuangguoColors.CrimsonHot
                                hasSavedOverride -> HuangguoColors.MangoGold
                                else -> HuangguoColors.TextSecondary
                            },
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    when {
                                        !corruptionNotice.isNullOrBlank() -> HuangguoColors.ErrorSoftBg
                                        hasSavedOverride -> HuangguoColors.AccentSoftBg
                                        else -> HuangguoColors.SurfaceElevated
                                    }
                                )
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }

                    if (!corruptionNotice.isNullOrBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.ErrorSoftBg)
                                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "当前项目模型路由覆盖已损坏，已阻止静默回退与相关新生产：",
                                color = HuangguoColors.CrimsonHot,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "$corruptionNotice。请重新保存路由，或点击「清除覆盖」显式恢复全局默认。",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                    }

                    // Current draft override summary card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = if (activeOverrides.isEmpty()) {
                                "当前所有模型均跟随全局默认设置，仅需在需要差异化配置时填写覆盖项。"
                            } else {
                                "已配置 ${activeOverrides.size} 项项目级覆盖（仅保存模型/供应商标识，不含 API Key）："
                            },
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        if (activeOverrides.isNotEmpty()) {
                            Text(
                                text = activeOverrides.joinToString(" · "),
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RoutingSectionHeader(title = "项目生图服务", hint = "项目级覆盖；全局槽位在模型中心统一配置")
                    ImageProviderChoices(configuredImageProviderId, imageProviderId) { selected ->
                        if (imageProviderId != selected) imageModelName = ""
                        imageProviderId = selected
                    }
                    if (!providerAvailable) {
                        Text("项目指定的生图服务不可用，请重新选择或前往模型中心配置。", color = HuangguoColors.ErrorInk)
                    }
                    onOpenModelCenter?.let { openModels ->
                        TextButton(onClick = openModels) { Text("配置导演、编剧、绘图、兜底绘图和视觉模型") }
                    }
                    if (imageProviderId != ImageProviderType.LOCAL_KEYFRAME.id) {
                        RoutingSectionHeader(
                            title = "漫画生图模型",
                            hint = globalDefaultImageModel.trim()
                                .takeIf { it.isNotEmpty() }
                                ?.let { "全局默认：$it" }
                        )
                        OutlinedTextField(
                            value = imageModelName,
                            onValueChange = { imageModelName = it },
                            label = { Text("生图模型名（留空则跟随全局默认）") },
                            singleLine = true,
                            colors = studioFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            ChipButton(
                                label = ROUTING_FOLLOW_GLOBAL_LABEL,
                                selected = imageModelName.isBlank()
                            ) {
                                imageModelName = ""
                            }
                            imageModelPresets.forEach { preset ->
                                ChipButton(
                                    label = preset,
                                    selected = imageModelName.trim() == preset
                                ) {
                                    imageModelName = preset
                                }
                            }
                        }
                    }

                    RoutingSectionHeader(
                        title = "编剧 / 分镜 LLM 模型",
                        hint = globalDefaultLlmModel.trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let { "全局默认：$it" }
                    )
                    OutlinedTextField(
                        value = llmModelName,
                        onValueChange = { llmModelName = it },
                        label = { Text("LLM 模型名（留空则跟随全局默认）") },
                        singleLine = true,
                        colors = studioFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = ROUTING_FOLLOW_GLOBAL_LABEL,
                            selected = llmModelName.isBlank()
                        ) {
                            llmModelName = ""
                        }
                        llmModelPresets.forEach { preset ->
                            ChipButton(
                                label = preset,
                                selected = llmModelName.trim() == preset
                            ) {
                                llmModelName = preset
                            }
                        }
                    }
                }

                // Inline security guard warning if user pasted a secret
                if (secretViolationField != null) {
                    Text(
                        text = "检测到「$secretViolationField」疑似包含明文密钥/Token，项目路由仅允许填写模型名或供应商标识。",
                        color = HuangguoColors.ErrorInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }

                // Footer action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onClearRouting,
                        modifier = Modifier.testTag(ROUTING_CLEAR_BUTTON_TAG)
                    ) {
                        Text(
                            text = "恢复全局默认",
                            color = if (currentConfig.hasComicOverride() || draftConfig.hasComicOverride()) {
                                HuangguoColors.CrimsonHot
                            } else {
                                HuangguoColors.TextSecondary
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag(ROUTING_CANCEL_BUTTON_TAG)
                        ) {
                            Text(
                                text = "取消",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 13.sp
                            )
                        }
                        TextButton(
                            enabled = secretViolationField == null && providerAvailable,
                            onClick = { onSaveRouting(draftConfig) },
                            modifier = Modifier.testTag(ROUTING_SAVE_BUTTON_TAG)
                        ) {
                            Text(
                                text = "保存项目路由",
                                color = if (secretViolationField == null && providerAvailable) {
                                    HuangguoColors.MangoGold
                                } else {
                                    HuangguoColors.TextMuted
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoutingSectionHeader(
    title: String,
    hint: String? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
        if (!hint.isNullOrBlank()) {
            Text(
                text = hint,
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
