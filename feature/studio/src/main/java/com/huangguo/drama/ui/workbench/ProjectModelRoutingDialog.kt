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
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

const val ROUTING_STATUS_BADGE_TAG = "project_routing_status_badge"
const val ROUTING_DIALOG_SURFACE_TAG = "project_routing_dialog_surface"
const val ROUTING_SAVE_BUTTON_TAG = "project_routing_save_button"
const val ROUTING_CLEAR_BUTTON_TAG = "project_routing_clear_button"
const val ROUTING_CANCEL_BUTTON_TAG = "project_routing_cancel_button"
const val ROUTING_FOLLOW_GLOBAL_LABEL = "跟随全局默认"

private val DEFAULT_VIDEO_RESOLUTIONS = listOf("480p", "720p", "768p", "1080p")
private val DEFAULT_LLM_MODEL_PRESETS = listOf(
    "deepseek-chat",
    "deepseek-reasoner",
    "gpt-4o-mini",
    "claude-3-5-sonnet"
)

/**
 * 返回项目路由状态徽章显示文案。
 */
fun formatRoutingStatusLabel(config: ProjectModelRoutingConfig): String =
    if (config.hasAnyOverride()) "独立模型路由" else "全局默认模型"

/**
 * 将已生效的项目级路由覆盖字段格式化为可读摘要列表。
 */
fun summarizeRoutingOverrides(config: ProjectModelRoutingConfig): List<String> {
    val items = mutableListOf<String>()
    config.videoProviderId.trim().takeIf { it.isNotEmpty() }?.let { id ->
        items += "视频引擎: ${resolveVideoProviderLabel(id)}"
    }
    config.videoModelName.trim().takeIf { it.isNotEmpty() }?.let { model ->
        items += "视频模型: $model"
    }
    config.videoResolution.trim().takeIf { it.isNotEmpty() }?.let { res ->
        items += "视频分辨率: $res"
    }
    config.imageModelName.trim().takeIf { it.isNotEmpty() }?.let { model ->
        items += "生图模型: $model"
    }
    config.llmModelName.trim().takeIf { it.isNotEmpty() }?.let { model ->
        items += "编剧 LLM: $model"
    }
    config.ttsProviderType.trim().takeIf { it.isNotEmpty() }?.let { id ->
        items += "配音 TTS: ${resolveTtsProviderLabel(id)}"
    }
    config.lipSyncProviderType.trim().takeIf { it.isNotEmpty() }?.let { id ->
        items += "对口型: ${resolveLipSyncProviderLabel(id)}"
    }
    return items
}

/**
 * 基于当前配置与编辑中的表单字段构建标准化后的 [ProjectModelRoutingConfig]。
 * 空白字符串会被规范化为 `""`（表示跟随全局默认）。
 */
fun buildUpdatedRoutingConfig(
    base: ProjectModelRoutingConfig,
    videoProviderId: String = base.videoProviderId,
    videoModelName: String = base.videoModelName,
    videoResolution: String = base.videoResolution,
    imageModelName: String = base.imageModelName,
    llmModelName: String = base.llmModelName,
    ttsProviderType: String = base.ttsProviderType,
    lipSyncProviderType: String = base.lipSyncProviderType,
    nowMs: Long = System.currentTimeMillis()
): ProjectModelRoutingConfig = ProjectModelRoutingConfig(
    projectId = base.projectId.trim(),
    videoProviderId = videoProviderId.trim(),
    videoModelName = videoModelName.trim(),
    videoResolution = videoResolution.trim(),
    imageModelName = imageModelName.trim(),
    llmModelName = llmModelName.trim(),
    ttsProviderType = ttsProviderType.trim(),
    lipSyncProviderType = lipSyncProviderType.trim(),
    updatedAtMs = if (nowMs > 0L) nowMs else base.updatedAtMs
)

/**
 * 校验路由配置是否误填了疑似明文 API Key / Token；命中时返回字段名称，否则返回 `null`。
 */
fun findSecretViolationField(config: ProjectModelRoutingConfig): String? {
    val fields = listOf(
        "视频引擎" to config.videoProviderId,
        "视频模型" to config.videoModelName,
        "视频分辨率" to config.videoResolution,
        "生图模型" to config.imageModelName,
        "编剧 LLM 模型" to config.llmModelName,
        "配音 TTS 供应商" to config.ttsProviderType,
        "对口型供应商" to config.lipSyncProviderType
    )
    return fields.firstOrNull { (_, value) ->
        ProjectModelRoutingStore.containsLikelySecret(value)
    }?.first
}

fun resolveVideoProviderLabel(providerId: String): String {
    val clean = providerId.trim()
    return VideoProviderType.entries.firstOrNull { it.id == clean }?.shortBadge ?: clean
}

fun resolveTtsProviderLabel(providerId: String): String {
    val clean = providerId.trim()
    return when (TtsProviderType.entries.firstOrNull { it.id == clean }) {
        TtsProviderType.OPENAI_COMPAT_TTS -> "OpenAI 兼容 TTS"
        TtsProviderType.FISH_SPEECH -> "Fish Speech"
        TtsProviderType.MINIMAX_TTS -> "MiniMax Speech"
        TtsProviderType.DASHSCOPE_COSYVOICE -> "百炼 CosyVoice"
        TtsProviderType.LOCAL_SYNTH_TTS -> "本地 Android TTS"
        null -> clean
    }
}

fun resolveLipSyncProviderLabel(providerId: String): String {
    val clean = providerId.trim()
    return when (LipSyncProviderType.entries.firstOrNull { it.id == clean }) {
        LipSyncProviderType.KLING_LIPSYNC -> "可灵对口型"
        LipSyncProviderType.MUSETALK_COMPAT -> "MuseTalk 1.5"
        LipSyncProviderType.FAL_LATENTSYNC -> "fal.ai LatentSync"
        LipSyncProviderType.DISABLED -> "关闭对口型"
        null -> clean
    }
}

fun availableResolutionsForProvider(videoProviderId: String): List<String> {
    val clean = videoProviderId.trim()
    return VideoProviderType.entries
        .firstOrNull { it.id == clean }
        ?.capabilities()
        ?.supportedResolutions
        ?.takeIf { it.isNotEmpty() }
        ?: DEFAULT_VIDEO_RESOLUTIONS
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
    val hasOverride = routingConfig.hasAnyOverride()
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

/**
 * 项目级模型路由覆盖弹窗（Light Studio 风格）。
 *
 * 严格对应 [ProjectModelRoutingConfig] 的全部 7 个覆盖字段：
 * `videoProviderId`、`videoModelName`、`videoResolution`、`imageModelName`、
 * `llmModelName`、`ttsProviderType`、`lipSyncProviderType`。
 */
@Composable
fun ProjectModelRoutingDialog(
    projectTitle: String,
    currentConfig: ProjectModelRoutingConfig,
    availableVideoProviders: List<VideoProviderType> = VideoProviderType.entries,
    availableTtsProviders: List<TtsProviderType> = TtsProviderType.entries,
    availableLipSyncProviders: List<LipSyncProviderType> = LipSyncProviderType.entries,
    globalDefaultVideoProviderId: String = "",
    globalDefaultLlmModel: String = "",
    globalDefaultImageModel: String = "",
    corruptionNotice: String? = null,
    onSaveRouting: (ProjectModelRoutingConfig) -> Unit,
    onClearRouting: () -> Unit,
    onDismiss: () -> Unit
) {
    var videoProviderId by remember(currentConfig) { mutableStateOf(currentConfig.videoProviderId) }
    var videoModelName by remember(currentConfig) { mutableStateOf(currentConfig.videoModelName) }
    var videoResolution by remember(currentConfig) { mutableStateOf(currentConfig.videoResolution) }
    var imageModelName by remember(currentConfig) { mutableStateOf(currentConfig.imageModelName) }
    var llmModelName by remember(currentConfig) { mutableStateOf(currentConfig.llmModelName) }
    var ttsProviderType by remember(currentConfig) { mutableStateOf(currentConfig.ttsProviderType) }
    var lipSyncProviderType by remember(currentConfig) { mutableStateOf(currentConfig.lipSyncProviderType) }

    val draftConfig = remember(
        currentConfig.projectId,
        videoProviderId,
        videoModelName,
        videoResolution,
        imageModelName,
        llmModelName,
        ttsProviderType,
        lipSyncProviderType
    ) {
        buildUpdatedRoutingConfig(
            base = currentConfig,
            videoProviderId = videoProviderId,
            videoModelName = videoModelName,
            videoResolution = videoResolution,
            imageModelName = imageModelName,
            llmModelName = llmModelName,
            ttsProviderType = ttsProviderType,
            lipSyncProviderType = lipSyncProviderType,
            nowMs = currentConfig.updatedAtMs
        )
    }

    val activeOverrides = remember(draftConfig) { summarizeRoutingOverrides(draftConfig) }
    val secretViolationField = remember(draftConfig) { findSecretViolationField(draftConfig) }
    val resolutionOptions = remember(videoProviderId, videoResolution) {
        val base = availableResolutionsForProvider(videoProviderId)
        val trimmed = videoResolution.trim()
        if (trimmed.isNotEmpty() && trimmed !in base) base + trimmed else base
    }
    val selectedVideoProvider = remember(videoProviderId, availableVideoProviders) {
        availableVideoProviders.firstOrNull { it.id == videoProviderId.trim() }
    }
    val imageModelPresets = remember(globalDefaultImageModel) {
        buildList {
            globalDefaultImageModel.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
            ImageProviderType.entries.forEach { preset ->
                if (preset.defaultModel !in this) add(preset.defaultModel)
            }
        }
    }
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
                        val hasSavedOverride = currentConfig.hasAnyOverride()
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

                // Scrollable form body for all 7 ProjectModelRoutingConfig fields
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // 1. videoProviderId
                    RoutingSectionHeader(
                        title = "视频生成引擎",
                        hint = globalDefaultVideoProviderId.trim()
                            .takeIf { it.isNotEmpty() }
                            ?.let { "全局默认：${resolveVideoProviderLabel(it)}" }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = ROUTING_FOLLOW_GLOBAL_LABEL,
                            selected = videoProviderId.isBlank()
                        ) {
                            videoProviderId = ""
                        }
                        availableVideoProviders.forEach { provider ->
                            ChipButton(
                                label = provider.shortBadge,
                                selected = videoProviderId.trim() == provider.id
                            ) {
                                videoProviderId = provider.id
                            }
                        }
                    }

                    // 2. videoModelName
                    RoutingSectionHeader(
                        title = "视频模型名称",
                        hint = selectedVideoProvider?.let { "推荐默认：${it.defaultModel}" }
                    )
                    OutlinedTextField(
                        value = videoModelName,
                        onValueChange = { videoModelName = it },
                        label = { Text("视频模型名（留空则跟随全局默认）") },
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
                            selected = videoModelName.isBlank()
                        ) {
                            videoModelName = ""
                        }
                        selectedVideoProvider?.let { provider ->
                            ChipButton(
                                label = provider.defaultModel,
                                selected = videoModelName.trim() == provider.defaultModel
                            ) {
                                videoModelName = provider.defaultModel
                            }
                        }
                    }

                    // 3. videoResolution
                    RoutingSectionHeader(title = "视频分辨率")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = ROUTING_FOLLOW_GLOBAL_LABEL,
                            selected = videoResolution.isBlank()
                        ) {
                            videoResolution = ""
                        }
                        resolutionOptions.forEach { res ->
                            ChipButton(
                                label = res,
                                selected = videoResolution.trim() == res
                            ) {
                                videoResolution = res
                            }
                        }
                    }

                    // 4. imageModelName
                    RoutingSectionHeader(
                        title = "生图关键帧模型",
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

                    // 5. llmModelName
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

                    // 6. ttsProviderType
                    RoutingSectionHeader(title = "配音 TTS 供应商")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = ROUTING_FOLLOW_GLOBAL_LABEL,
                            selected = ttsProviderType.isBlank()
                        ) {
                            ttsProviderType = ""
                        }
                        availableTtsProviders.forEach { provider ->
                            ChipButton(
                                label = resolveTtsProviderLabel(provider.id),
                                selected = ttsProviderType.trim() == provider.id
                            ) {
                                ttsProviderType = provider.id
                            }
                        }
                    }

                    // 7. lipSyncProviderType
                    RoutingSectionHeader(title = "口型同步供应商")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ChipButton(
                            label = ROUTING_FOLLOW_GLOBAL_LABEL,
                            selected = lipSyncProviderType.isBlank()
                        ) {
                            lipSyncProviderType = ""
                        }
                        availableLipSyncProviders.forEach { provider ->
                            ChipButton(
                                label = resolveLipSyncProviderLabel(provider.id),
                                selected = lipSyncProviderType.trim() == provider.id
                            ) {
                                lipSyncProviderType = provider.id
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
                            color = if (currentConfig.hasAnyOverride() || draftConfig.hasAnyOverride()) {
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
                            enabled = secretViolationField == null,
                            onClick = {
                                onSaveRouting(
                                    buildUpdatedRoutingConfig(
                                        base = currentConfig,
                                        videoProviderId = videoProviderId,
                                        videoModelName = videoModelName,
                                        videoResolution = videoResolution,
                                        imageModelName = imageModelName,
                                        llmModelName = llmModelName,
                                        ttsProviderType = ttsProviderType,
                                        lipSyncProviderType = lipSyncProviderType
                                    )
                                )
                            },
                            modifier = Modifier.testTag(ROUTING_SAVE_BUTTON_TAG)
                        ) {
                            Text(
                                text = "保存项目路由",
                                color = if (secretViolationField == null) {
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
