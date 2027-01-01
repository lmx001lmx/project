package com.huangguo.drama.ui.agent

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderCatalog
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentProviderProbeResult
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.agent.CompactionConfig
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.domain.model.ImageModelCapabilityRegistry
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ModelTimeout
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentModelProfileEditorDialog(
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

    val editorId = rememberSaveable(seed?.id) { seed?.id ?: "profile_${java.util.UUID.randomUUID()}" }
    val editorMemory: AgentModelEditorMemory = androidx.lifecycle.viewmodel.compose.viewModel()
    var name by rememberSaveable(editorId) { mutableStateOf(seed?.name ?: "") }
    var providerKind by rememberSaveable(editorId) { mutableStateOf(seed?.providerKind ?: AgentProviderKind.OPENAI_COMPATIBLE) }
    var baseUrl by rememberSaveable(editorId) { mutableStateOf(seed?.baseUrl ?: "https://api.openai.com/v1") }
    var modelName by rememberSaveable(editorId) { mutableStateOf(seed?.modelName ?: "") }
    val connection = providerKind to AgentProviderCatalog.normalizeConnectionUrl(baseUrl)
    val sameConnection = seed?.sameConnection(providerKind, baseUrl) == true
    val hasStoredKey = sameConnection && seedHasKey
    var apiKeyInput by editorMemory.keyFor(editorId, providerKind.name, connection.second)
    var showApiKey by remember(editorId) { mutableStateOf(false) }
    var clearedExistingKey by rememberSaveable(editorId, connection) { mutableStateOf(false) }

    var thinkingEnabled by rememberSaveable(editorId) { mutableStateOf(seed?.thinkingEnabled ?: false) }
    var thinkingEffort by rememberSaveable(editorId) { mutableStateOf(seed?.thinkingEffort ?: AgentThinkingEffort.MEDIUM) }

    var maxConcurrencyText by rememberSaveable(editorId) { mutableStateOf((seed?.maxConcurrency ?: 2).toString()) }
    var rpmLimitText by rememberSaveable(editorId) { mutableStateOf((seed?.rpmLimit ?: 30).toString()) }
    var timeoutSecText by rememberSaveable(editorId) { mutableStateOf((seed?.timeoutSec ?: ModelTimeout.DEFAULT_SECONDS).toString()) }
    var temperatureText by rememberSaveable(editorId) { mutableStateOf((seed?.temperature ?: 0.2).toString()) }
    var maxTokensText by rememberSaveable(editorId) {
        mutableStateOf((seed?.maxTokens ?: 8192).takeIf { it > 0 }?.toString().orEmpty())
    }
    var manualCompactionMaxCharsText by rememberSaveable(editorId) {
        mutableStateOf((seed?.manualCompactionMaxChars ?: CompactionConfig().maxTotalChars).toString())
    }
    var maxRetriesText by rememberSaveable(editorId) {
        mutableStateOf(seed?.maxRetries?.toString().orEmpty())
    }
    var maxConsecutiveFailuresText by rememberSaveable(editorId) {
        mutableStateOf(seed?.maxConsecutiveFailures?.toString().orEmpty())
    }
    var imageSizeText by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageSize.orEmpty())
    }
    var imageQuality by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageQuality?.trim()?.takeIf { it.isNotEmpty() })
    }
    var imageOutputFormat by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageOutputFormat?.trim()?.takeIf { it.isNotEmpty() })
    }
    var imageInputFidelity by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageInputFidelity?.trim()?.takeIf { it.isNotEmpty() })
    }
    var imageMagpieMode by rememberSaveable(editorId) { mutableStateOf(seed?.imageMagpieMode == true) }
    var imageModelFamilyName by rememberSaveable(editorId) {
        mutableStateOf((seed?.imageModelFamily ?: ImageModelFamily.AUTO).name)
    }
    val selectedImageModelFamily = runCatching { ImageModelFamily.valueOf(imageModelFamilyName) }
        .getOrDefault(ImageModelFamily.AUTO)
    var imageUseEditsDirectUpload by rememberSaveable(editorId) {
        mutableStateOf(imageMagpieMode || seed?.imageUseEditsDirectUpload == true)
    }
    var imageUseImageArray by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageUseImageArray ?: false)
    }
    var imageMaxReferenceImagesText by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageMaxReferenceImages?.toString().orEmpty())
    }
    var comfyUiWorkflowJsonText by rememberSaveable(editorId) {
        mutableStateOf(seed?.comfyUiWorkflowJson.orEmpty())
    }
    var imageCostPerCallCnyText by rememberSaveable(editorId) {
        mutableStateOf(seed?.imageCostPerCallCny?.takeIf { it.isFinite() && it >= 0.0 }?.toString().orEmpty())
    }
    var showAdvanced by rememberSaveable(editorId) { mutableStateOf(false) }
    var providerMenuExpanded by rememberSaveable(editorId) { mutableStateOf(false) }

    var isProbing by remember(connection, apiKeyInput, clearedExistingKey) { mutableStateOf(false) }
    var probeResult by remember(connection, apiKeyInput, clearedExistingKey) { mutableStateOf<AgentProviderProbeResult?>(null) }
    var probeJob by remember(editorId) { mutableStateOf<Job?>(null) }
    DisposableEffect(connection, apiKeyInput, clearedExistingKey) {
        onDispose { probeJob?.cancel() }
    }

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

    val isRemoteEndpoint = providerKind != AgentProviderKind.LOCAL_BUILTIN
    val requiresApiKey = isRemoteEndpoint && providerKind != AgentProviderKind.COMFYUI

    val trimmedBaseUrl = baseUrl.trim()
    val isBaseUrlInvalid = isRemoteEndpoint && trimmedBaseUrl.isNotBlank() &&
        !trimmedBaseUrl.startsWith("http://", ignoreCase = true) &&
        !trimmedBaseUrl.startsWith("https://", ignoreCase = true)
    val parsedConcurrency = maxConcurrencyText.trim().toIntOrNull()
    val isConcurrencyOutOfRange = parsedConcurrency == null || parsedConcurrency !in 1..ImageModelConfig.MAX_CONCURRENCY_LIMIT
    val parsedRpm = rpmLimitText.trim().toIntOrNull()
    val isRpmOutOfRange = parsedRpm == null || parsedRpm !in 1..600
    val parsedTimeout = timeoutSecText.trim().toIntOrNull()
    val isTimeoutOutOfRange = parsedTimeout == null || parsedTimeout !in ModelTimeout.IDLE_SECONDS
    val parsedTemp = temperatureText.trim().toDoubleOrNull()
    val isTempOutOfRange = parsedTemp == null || parsedTemp !in 0.0..2.0
    val parsedMaxTokens = maxTokensText.trim().toIntOrNull()
    val isMaxTokensOutOfRange = maxTokensText.isNotBlank() &&
        (parsedMaxTokens == null || parsedMaxTokens <= 0)
    val parsedManualCompactionMaxChars = manualCompactionMaxCharsText.trim().toIntOrNull()
    val isManualCompactionInvalid = parsedManualCompactionMaxChars == null || parsedManualCompactionMaxChars <= 0
    val showImageRetryField = boundSlots.isEmpty() ||
        AgentModelSlot.IMAGE in boundSlots ||
        AgentModelSlot.IMAGE_FALLBACK in boundSlots ||
        providerKind == AgentProviderKind.COMFYUI ||
        seed?.maxRetries != null ||
        seed?.maxConsecutiveFailures != null
    val parsedMaxRetries = maxRetriesText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
    val isMaxRetriesOutOfRange = showImageRetryField && maxRetriesText.isNotBlank() &&
        (parsedMaxRetries == null || parsedMaxRetries !in 0..ImageModelConfig.MAX_RETRIES_LIMIT)
    val parsedMaxConsecutiveFailures = maxConsecutiveFailuresText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
    val isMaxConsecutiveFailuresOutOfRange = showImageRetryField && maxConsecutiveFailuresText.isNotBlank() &&
        (parsedMaxConsecutiveFailures == null ||
            parsedMaxConsecutiveFailures !in 1..ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
    val parsedMaxRefImages = imageMaxReferenceImagesText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()
    val isMaxRefImagesOutOfRange = showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE &&
        imageUseEditsDirectUpload && imageMaxReferenceImagesText.isNotBlank() &&
        (parsedMaxRefImages == null || parsedMaxRefImages !in 0..ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
    val parsedImageCostPerCall = imageCostPerCallCnyText.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
    val isImageCostOutOfRange = showImageRetryField && imageCostPerCallCnyText.isNotBlank() &&
        (parsedImageCostPerCall == null || !parsedImageCostPerCall.isFinite() || parsedImageCostPerCall < 0.0)
    val acceptsKTierSize = providerKind == AgentProviderKind.OPENAI_COMPATIBLE && (
        imageMagpieMode ||
            ImageModelCapabilityRegistry.isAgnesImage(modelName, selectedImageModelFamily)
        )
    val isImageSizeInvalid = showImageRetryField && imageSizeText.isNotBlank() &&
        !(acceptsKTierSize && imageSizeText.trim().uppercase() in setOf("1K", "2K", "3K", "4K")) &&
        !Regex("""^\d{2,5}[xX×*]\d{2,5}$""").matches(imageSizeText.trim())
    val isComfyWorkflowInvalid = showImageRetryField && providerKind == AgentProviderKind.COMFYUI &&
        comfyUiWorkflowJsonText.isNotBlank() &&
        runCatching { Json.parseToJsonElement(comfyUiWorkflowJsonText.trim()) is JsonObject }.getOrDefault(false).not()

    val missingRequiredKeyOnConnectionChange = isRemoteEndpoint && requiresApiKey &&
        !sameConnection && apiKeyInput.isBlank()
    val canSave = !saving && providerKind in availableKinds && name.isNotBlank() &&
        modelName.isNotBlank() &&
        !isBaseUrlInvalid &&
        !missingRequiredKeyOnConnectionChange &&
        (!isRemoteEndpoint || trimmedBaseUrl.isNotBlank()) &&
        !isConcurrencyOutOfRange &&
        !isRpmOutOfRange &&
        !isTimeoutOutOfRange &&
        !isTempOutOfRange &&
        !isMaxTokensOutOfRange &&
        !isManualCompactionInvalid &&
        !isMaxRetriesOutOfRange &&
        !isMaxConsecutiveFailuresOutOfRange &&
        !isMaxRefImagesOutOfRange &&
        !isImageCostOutOfRange &&
        !isImageSizeInvalid &&
        !isComfyWorkflowInvalid

    val effectiveAlias = rememberSaveable(editorId, connection) {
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
                .testTag("agentModelProfileEditorDialog")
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
                                            imageMagpieMode = false
                                            imageModelFamilyName = ImageModelFamily.AUTO.name
                                            imageUseEditsDirectUpload = false
                                            imageUseImageArray = false
                                            imageSizeText = ""
                                            imageQuality = null
                                            imageOutputFormat = null
                                            imageInputFidelity = null
                                            imageMaxReferenceImagesText = ""
                                            imageCostPerCallCnyText = ""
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
                                        when (kind) {
                                            AgentProviderKind.LOCAL_BUILTIN -> {
                                                baseUrl = ""
                                                if (modelName.isBlank()) modelName = "local-demo-engine"
                                            }
                                            AgentProviderKind.COMFYUI -> {
                                                if (baseUrl.isBlank() || baseUrl == "https://api.openai.com/v1") {
                                                    baseUrl = "http://127.0.0.1:8188"
                                                }
                                                if (modelName.isBlank()) modelName = "sd_xl_base_1.0.safetensors"
                                            }
                                            else -> Unit
                                        }
                                    }
                                )
                            }
                        }
                    }


                    if (providerKind !in availableKinds) Text("当前地址与已绑定槽位不兼容", color = HuangguoColors.CrimsonHot)
                    if (isRemoteEndpoint) {
                        OutlinedTextField(
                            value = baseUrl,
                            onValueChange = { baseUrl = it },
                            label = {
                                Text(
                                    if (providerKind == AgentProviderKind.COMFYUI) {
                                        "ComfyUI Base URL（如 http://127.0.0.1:8188）"
                                    } else {
                                        "Base URL（如 https://api.openai.com/v1）"
                                    }
                                )
                            },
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
                        } else if (seedHasKey && !sameConnection && requiresApiKey) {
                            Text("连接已经改变，请重新填写此连接的密钥。", color = HuangguoColors.WarningInk)
                        } else if (missingRequiredKeyOnConnectionChange) {
                            Text("请填写此连接的 API 密钥后保存。", color = HuangguoColors.WarningInk)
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
                                    when {
                                        providerKind == AgentProviderKind.COMFYUI && hasStoredKey && !clearedExistingKey ->
                                            "Bearer Token（已保存，留空沿用）"
                                        providerKind == AgentProviderKind.COMFYUI ->
                                            "Bearer Token（选填，留空免鉴权）"
                                        hasStoredKey && !clearedExistingKey ->
                                            "API Key（已加密保存，留空则沿用现密钥）"
                                        else -> "API Key"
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
                    if (onProbeProvider != null && isRemoteEndpoint) {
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
                                    probeJob = scope.launch {
                                        try {
                                            probeResult = runCatchingCancellable {
                                                onProbeProvider(kind, trimmedBaseUrl, rawKey, fallback)
                                            }.getOrElse { err ->
                                                AgentProviderProbeResult(ok = false, message = "检测失败，请检查连接及密钥")
                                            }
                                        } finally {
                                            isProbing = false
                                        }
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

                    // No model-ID allowlist: the upstream service validates this opt-in setting.
                    ThinkingModeControlPanel(
                        enabled = thinkingEnabled,
                        effort = thinkingEffort,
                        onToggleEnabled = { thinkingEnabled = it },
                        onSelectEffort = {
                            thinkingEnabled = true
                            thinkingEffort = it
                        }
                    )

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
                            text = "高级参数（并发 ${maxConcurrencyText.trim().ifBlank { "2" }} 路 / RPM / 超时 / 温度 / Max Tokens）",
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
                                    label = { Text("最大并发 (1-${ImageModelConfig.MAX_CONCURRENCY_LIMIT})") },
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
                                    label = { Text("读取超时（秒）") },
                                    supportingText = { Text("${ModelTimeout.IDLE_SECONDS.first}–${ModelTimeout.IDLE_SECONDS.last} 秒无数据时断开") },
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
                                label = { Text("Max Tokens（留空不主动限制）") },
                                singleLine = true,
                                isError = isMaxTokensOutOfRange,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = fieldColors,
                                supportingText = {
                                    Text(
                                        if (providerKind == AgentProviderKind.ANTHROPIC) {
                                            "Anthropic 协议要求预算，留空将自动补最小合法值"
                                        } else {
                                            "可填任意正整数；留空不发送输出上限"
                                        }
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("agentMaxTokensInput")
                            )
                            OutlinedTextField(
                                value = manualCompactionMaxCharsText,
                                onValueChange = { manualCompactionMaxCharsText = it },
                                label = { Text("手动压缩目标（字符）") },
                                singleLine = true,
                                isError = isManualCompactionInvalid,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = fieldColors,
                                supportingText = {
                                    Text(
                                        if (isManualCompactionInvalid) "请输入正整数"
                                        else "使用总控模型的目标，仅点击对话中的压缩按钮后生效；不自动压缩，完整历史保留"
                                    )
                                },
                                modifier = Modifier.fillMaxWidth().testTag("agentManualCompactionMaxCharsInput")
                            )
                            if (showImageRetryField) {
                                OutlinedTextField(
                                    value = maxRetriesText,
                                    onValueChange = { maxRetriesText = it },
                                    label = { Text("生图重试次数 (0-${ImageModelConfig.MAX_RETRIES_LIMIT}，留空跟随全局)") },
                                    singleLine = true,
                                    isError = isMaxRetriesOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = fieldColors,
                                    supportingText = {
                                        Text(
                                            if (isMaxRetriesOutOfRange) {
                                                "请输入 0-${ImageModelConfig.MAX_RETRIES_LIMIT} 的整数，或留空跟随全局生图配置"
                                            } else {
                                                "仅用于生图模型：对 429、503、建连前失败及图片下载抖动退避重试"
                                            }
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("agentImageMaxRetriesInput")
                                )
                                OutlinedTextField(
                                    value = maxConsecutiveFailuresText,
                                    onValueChange = { maxConsecutiveFailuresText = it },
                                    label = {
                                        Text("连续生图失败中断阈值 (1-${ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT}，留空跟随全局)")
                                    },
                                    singleLine = true,
                                    isError = isMaxConsecutiveFailuresOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    colors = fieldColors,
                                    supportingText = {
                                        Text(
                                            if (isMaxConsecutiveFailuresOutOfRange) {
                                                "请输入 1-${ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT} 的整数，或留空跟随全局生图配置"
                                            } else {
                                                "批量生图遇到单张失败会继续；连续达到该次数后停止提交排队图片"
                                            }
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth().testTag("agentImageMaxConsecutiveFailuresInput")
                                )
                                OutlinedTextField(
                                    value = imageSizeText,
                                    onValueChange = { imageSizeText = it },
                                    label = { Text(if (acceptsKTierSize) "分辨率（1K / 2K / 3K / 4K 或宽x高）" else "默认出图分辨率（如 960x1280，留空沿用默认）") },
                                    singleLine = true,
                                    isError = isImageSizeInvalid,
                                    supportingText = if (isImageSizeInvalid) {
                                        { Text("格式无效，请输入如 960x1280 的宽高尺寸") }
                                    } else null,
                                    colors = fieldColors,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    val isSunburstPreset = modelName.trim().equals("gpt-image-2.6-sunburst", ignoreCase = true) &&
                                        imageQuality.equals("high", ignoreCase = true) &&
                                        imageOutputFormat.equals("png", ignoreCase = true) &&
                                        imageInputFidelity.equals("high", ignoreCase = true) &&
                                        imageSizeText.trim().equals("1024x1536", ignoreCase = true)
                                    val isFlashPreset = modelName.trim().equals("agnes-image-2.5-flash", ignoreCase = true) &&
                                        imageQuality == null &&
                                        imageOutputFormat == null &&
                                        imageInputFidelity == null &&
                                        imageSizeText.trim().equals("960x1440", ignoreCase = true)
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 10.dp, vertical = 9.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "双模生图预设（一键填充模型 ID / 分辨率 / 质量参数）",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            ImageProfileOptionChip(
                                                label = "Sunburst 预设",
                                                selected = isSunburstPreset,
                                                tag = "agentImagePresetSunburst",
                                                onClick = {
                                                    modelName = "gpt-image-2.6-sunburst"
                                                    imageModelFamilyName = ImageModelFamily.GPT_IMAGE_26_SUNBURST.name
                                                    imageQuality = "high"
                                                    imageOutputFormat = "png"
                                                    imageInputFidelity = "high"
                                                    imageSizeText = "1024x1536"
                                                }
                                            )
                                            ImageProfileOptionChip(
                                                label = "Flash 预设",
                                                selected = isFlashPreset,
                                                tag = "agentImagePresetFlash",
                                                onClick = {
                                                    modelName = "agnes-image-2.5-flash"
                                                    imageModelFamilyName = ImageModelFamily.AGNES_IMAGE_25_FLASH.name
                                                    imageQuality = null
                                                    imageOutputFormat = null
                                                    imageInputFidelity = null
                                                    imageSizeText = "960x1440"
                                                }
                                            )
                                        }
                                        ImageOptionChipRow(
                                            title = "质量（quality）",
                                            options = IMAGE_QUALITY_OPTIONS,
                                            selectedValue = imageQuality,
                                            tagPrefix = "agentImageQuality",
                                            onSelect = { imageQuality = it }
                                        )
                                        ImageOptionChipRow(
                                            title = "输出格式（output_format）",
                                            options = IMAGE_OUTPUT_FORMAT_OPTIONS,
                                            selectedValue = imageOutputFormat,
                                            tagPrefix = "agentImageOutputFormat",
                                            onSelect = { imageOutputFormat = it }
                                        )
                                        ImageOptionChipRow(
                                            title = "参考保真（input_fidelity）",
                                            options = IMAGE_INPUT_FIDELITY_OPTIONS,
                                            selectedValue = imageInputFidelity,
                                            tagPrefix = "agentImageInputFidelity",
                                            onSelect = { imageInputFidelity = it }
                                        )
                                        Text(
                                            text = "选「默认」时继承全局配置；GPT-Image 推荐 high/png/high，Agnes Flash 建议保持默认",
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.5.sp
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = imageCostPerCallCnyText,
                                    onValueChange = { imageCostPerCallCnyText = it },
                                    label = { Text("单次生图估算费用（元，留空沿用默认）") },
                                    singleLine = true,
                                    isError = isImageCostOutOfRange,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    colors = fieldColors,
                                    supportingText = {
                                        if (isImageCostOutOfRange) Text("请输入大于等于 0 的数字")
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    ImageOptionChipRow(
                                        title = "底层模型协议（中转别名如 group/t、group/2 请手动指定）",
                                        options = ImageModelFamily.entries.map { it.name to it.label },
                                        selectedValue = selectedImageModelFamily.name,
                                        tagPrefix = "image_model_family",
                                        onSelect = { value ->
                                            imageModelFamilyName = value ?: ImageModelFamily.AUTO.name
                                        }
                                    )
                                    Text(
                                        text = selectedImageModelFamily.hint,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.sp
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("Magpie 生图网关", Modifier.weight(1f), color = HuangguoColors.TextPrimary)
                                        Switch(checked = imageMagpieMode, onCheckedChange = { enabled ->
                                            imageMagpieMode = enabled
                                            if (enabled) {
                                                imageUseEditsDirectUpload = true
                                                imageUseImageArray = false
                                            }
                                        })
                                    }
                                    if (imageMagpieMode) Text(
                                        "参考图免图床直传。GPT Image 使用原生蒙版，Seedream 和路由别名使用参考重绘。种子仅作本地记录，分辨率按型号限制适配。",
                                        color = HuangguoColors.TextMuted, fontSize = 11.sp
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("使用 /images/edits 表单直传参考图", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                            Text("无需外部图床，直接以 multipart 上传本地参考图", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                        }
                                        Switch(
                                            checked = imageUseEditsDirectUpload,
                                            enabled = !imageMagpieMode,
                                            onCheckedChange = {
                                                imageUseEditsDirectUpload = it
                                                if (it) imageUseImageArray = false
                                            }
                                        )
                                    }
                                    if (imageUseEditsDirectUpload) {
                                        OutlinedTextField(
                                            value = imageMaxReferenceImagesText,
                                            onValueChange = { imageMaxReferenceImagesText = it },
                                            label = { Text("直传参考图上限 (0-${ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT})") },
                                            singleLine = true,
                                            isError = isMaxRefImagesOutOfRange,
                                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                            colors = fieldColors,
                                            supportingText = {
                                                if (isMaxRefImagesOutOfRange) Text("请输入 0-${ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT} 的整数")
                                            },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    } else {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text("参考图使用 image[] 数组格式", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                                Text("仅适用于要求 image 数组字段的 OpenAI 兼容文生图网关", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                                            }
                                            Switch(
                                                checked = imageUseImageArray,
                                                onCheckedChange = { imageUseImageArray = it }
                                            )
                                        }
                                    }
                                }
                                if (providerKind == AgentProviderKind.COMFYUI) {
                                    OutlinedTextField(
                                        value = comfyUiWorkflowJsonText,
                                        onValueChange = { comfyUiWorkflowJsonText = it },
                                        label = { Text("ComfyUI 自定义工作流 JSON（留空使用内置模板）") },
                                        minLines = 3,
                                        maxLines = 6,
                                        isError = isComfyWorkflowInvalid,
                                        supportingText = if (isComfyWorkflowInvalid) {
                                            { Text("工作流不是合法的 JSON 对象，请检查括号与引号") }
                                        } else null,
                                        colors = fieldColors,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }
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
                            val finalId = editorId
                            val finalAlias = if (isRemoteEndpoint) effectiveAlias else ""
                            val updatedProfile = AgentModelProfile(
                                id = finalId,
                                name = name.trim(),
                                providerKind = providerKind,
                                baseUrl = if (isRemoteEndpoint) trimmedBaseUrl else "",
                                modelName = modelName.trim(),
                                apiKeyAlias = finalAlias,
                                maxConcurrency = (parsedConcurrency ?: 2).coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT),
                                rpmLimit = (parsedRpm ?: 30).coerceIn(1, 600),
                                timeoutSec = (parsedTimeout ?: ModelTimeout.DEFAULT_SECONDS).coerceIn(ModelTimeout.IDLE_SECONDS),
                                temperature = (parsedTemp ?: 0.2).coerceIn(0.0, 2.0),
                                maxTokens = parsedMaxTokens?.takeIf { it > 0 } ?: 0,
                                thinkingEnabled = thinkingEnabled,
                                thinkingEffort = thinkingEffort,
                                manualCompactionMaxChars = parsedManualCompactionMaxChars ?: CompactionConfig().maxTotalChars,
                                maxRetries = if (showImageRetryField) {
                                    parsedMaxRetries?.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT)
                                } else {
                                    seed?.maxRetries
                                },
                                maxConsecutiveFailures = if (showImageRetryField) {
                                    parsedMaxConsecutiveFailures?.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
                                } else {
                                    seed?.maxConsecutiveFailures
                                },
                                imageSize = if (showImageRetryField) {
                                    imageSizeText.trim().takeIf { it.isNotEmpty() }
                                } else {
                                    seed?.imageSize
                                },
                                imageQuality = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    imageQuality?.trim()?.takeIf { it.isNotEmpty() }
                                } else {
                                    seed?.imageQuality
                                },
                                imageOutputFormat = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    imageOutputFormat?.trim()?.takeIf { it.isNotEmpty() }
                                } else {
                                    seed?.imageOutputFormat
                                },
                                imageInputFidelity = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    imageInputFidelity?.trim()?.takeIf { it.isNotEmpty() }
                                } else {
                                    seed?.imageInputFidelity
                                },
                                imageMagpieMode = if (showImageRetryField) {
                                    providerKind == AgentProviderKind.OPENAI_COMPATIBLE && imageMagpieMode
                                } else seed?.imageMagpieMode == true,
                                imageModelFamily = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    selectedImageModelFamily
                                } else {
                                    seed?.imageModelFamily ?: ImageModelFamily.AUTO
                                },
                                imageUseImageArray = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    !imageUseEditsDirectUpload && imageUseImageArray
                                } else {
                                    seed?.imageUseImageArray
                                },
                                imageUseEditsDirectUpload = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE) {
                                    imageUseEditsDirectUpload
                                } else {
                                    seed?.imageUseEditsDirectUpload
                                },
                                imageMaxReferenceImages = if (showImageRetryField && providerKind == AgentProviderKind.OPENAI_COMPATIBLE && imageUseEditsDirectUpload) {
                                    parsedMaxRefImages?.coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
                                } else {
                                    seed?.imageMaxReferenceImages
                                },
                                comfyUiWorkflowJson = if (showImageRetryField && providerKind == AgentProviderKind.COMFYUI) {
                                    comfyUiWorkflowJsonText.trim().takeIf { it.isNotEmpty() }
                                } else {
                                    seed?.comfyUiWorkflowJson
                                },
                                imageCostPerCallCny = if (showImageRetryField) {
                                    parsedImageCostPerCall?.takeIf { it.isFinite() && it >= 0.0 }
                                } else {
                                    seed?.imageCostPerCallCny
                                }
                            )
                            val keyToSave = when {
                                !isRemoteEndpoint -> null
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

private val IMAGE_QUALITY_OPTIONS: List<Pair<String?, String>> = listOf(
    null to "默认",
    "low" to "low",
    "medium" to "medium",
    "high" to "high",
    "auto" to "auto"
)

private val IMAGE_OUTPUT_FORMAT_OPTIONS: List<Pair<String?, String>> = listOf(
    null to "默认",
    "png" to "png",
    "jpeg" to "jpeg",
    "webp" to "webp"
)

private val IMAGE_INPUT_FIDELITY_OPTIONS: List<Pair<String?, String>> = listOf(
    null to "默认",
    "low" to "low",
    "high" to "high"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ImageOptionChipRow(
    title: String,
    options: List<Pair<String?, String>>,
    selectedValue: String?,
    tagPrefix: String,
    onSelect: (String?) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            options.forEach { (value, label) ->
                val selected = (selectedValue == null && value == null) ||
                    (selectedValue != null && value != null && selectedValue.equals(value, ignoreCase = true))
                ImageProfileOptionChip(
                    label = label,
                    selected = selected,
                    tag = "${tagPrefix}_${value ?: "default"}",
                    onClick = { onSelect(value) }
                )
            }
        }
    }
}

@Composable
private fun ImageProfileOptionChip(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard,
        border = BorderStroke(
            1.dp,
            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
        ),
        modifier = Modifier.testTag(tag)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else HuangguoColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        )
    }
}
