package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ImageAndHostTab(
    draftMemory: ModelHubDraftMemory,
    imageHostConfig: ImageHostConfig,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null,
    onOpenModelRoles: (() -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "shared_image_model_card") {
            Wave8StudioCard {
                Text(
                    text = "绘图模型已统一收口到“模型与密钥 -> 导演与模型分工”，此处仅保留参考图上传所需的图床配置。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
                if (onOpenModelRoles != null) {
                    androidx.compose.material3.TextButton(onClick = onOpenModelRoles) {
                        Text("打开导演与模型分工")
                    }
                }
            }
        }
        item(key = "image_host_card") {
            ImageHostConfigCard(
                draftMemory = draftMemory,
                imageHostConfig = imageHostConfig,
                onSaveImageHost = onSaveImageHost,
                onNotice = onNotice,
                onProbeImageHostConnectivity = onProbeImageHostConnectivity
            )
        }
    }
}

@Composable
internal fun ImageModelConfigCard(
    draftMemory: ModelHubDraftMemory,
    imageConfig: ImageModelConfig,
    onSaveImage: (ImageModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageConnectivity: (suspend (ImageModelConfig) -> Result<String>)? = null
) {
    var imgProvider by draftMemory.state("image.provider", imageConfig) { imageConfig.providerType }
    var imgBaseUrl by draftMemory.state("image.baseUrl", imageConfig) { imageConfig.baseUrl }
    var imgModel by draftMemory.state("image.model", imageConfig) { imageConfig.modelName }
    val credential = draftMemory.state("image.credential", imageConfig) {
        ConnectionCredential(imageConfig.baseUrl, imageConfig.apiKey, imageConfig.providerType)
    }.value
    var magpie by draftMemory.state("image.magpie", imageConfig) { imageConfig.usesMagpie() }
    var useImageArray by draftMemory.state("image.useImageArray", imageConfig) { imageConfig.useImageArray }
    var useEditsDirectUpload by draftMemory.state("image.useEditsDirectUpload", imageConfig) { imageConfig.useEditsDirectUpload || imageConfig.usesMagpie() }
    var maxReferenceImages by draftMemory.state("image.maxReferenceImages", imageConfig) {
        imageConfig.maxReferenceImages.coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
    }
    var maxRetries by draftMemory.state("image.maxRetries", imageConfig) {
        imageConfig.effectiveMaxRetries()
    }
    var maxConcurrency by draftMemory.state("image.maxConcurrency", imageConfig) {
        imageConfig.effectiveMaxConcurrency()
    }
    var maxConcurrencyText by draftMemory.state("image.maxConcurrencyText", imageConfig) {
        imageConfig.effectiveMaxConcurrency().toString()
    }
    var maxConsecutiveFailures by draftMemory.state("image.maxConsecutiveFailures", imageConfig) {
        imageConfig.effectiveMaxConsecutiveFailures()
    }
    var imgSize by draftMemory.state("image.size", imageConfig) { imageConfig.size.ifBlank { "720x1280" } }
    var comfyUi by draftMemory.state("image.comfyUi", imageConfig) { imageConfig.comfyUi }
    var costPerCallText by draftMemory.state("image.costPerCall", imageConfig) {
        imageConfig.comfyUi.sanitizedCostPerCallCny().takeIf { it > 0.0 }?.toString().orEmpty()
    }
    LaunchedEffect(comfyUi.costPerCallCny) {
        val currentParsed = costPerCallText.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        if (currentParsed != comfyUi.sanitizedCostPerCallCny() && costPerCallText.isNotEmpty() && !costPerCallText.endsWith(".")) {
            costPerCallText = comfyUi.sanitizedCostPerCallCny().takeIf { it > 0.0 }?.toString().orEmpty()
        }
    }
    val draft = imageConfig.copy(
        providerType = imgProvider,
        baseUrl = imgBaseUrl.trim(),
        modelName = imgModel.trim(),
        apiKey = credential.forConnection(imgBaseUrl, imgProvider).trim(),
        size = imgSize.trim().ifBlank { "720x1280" },
        magpieMode = imgProvider == ImageProviderType.OPENAI_COMPAT && magpie,
        useImageArray = imgProvider == ImageProviderType.OPENAI_COMPAT && !useEditsDirectUpload && useImageArray,
        comfyUi = comfyUi,
        useEditsDirectUpload = imgProvider == ImageProviderType.OPENAI_COMPAT && useEditsDirectUpload,
        maxReferenceImages = if (imgProvider == ImageProviderType.OPENAI_COMPAT && useEditsDirectUpload) {
            maxReferenceImages.coerceIn(0, ImageModelConfig.MAX_DIRECT_EDIT_REFERENCE_LIMIT)
        } else {
            ImageModelConfig.DEFAULT_CLOUD_REFERENCE_LIMIT
        },
        maxRetries = maxRetries.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT),
        maxConcurrency = maxConcurrency.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT),
        maxConsecutiveFailures = maxConsecutiveFailures.coerceIn(1, ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT)
    )

    val imageReadyBadge = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> "本地演练画稿"
        imageConfig.providerType == ImageProviderType.COMFYUI ->
            if (imageConfig.isReadyForRemote()) "ComfyUI 已配置" else "待填服务地址"
        imageConfig.isReadyForRemote() -> "云端绘图已配置"
        else -> "待填 API Key"
    }
    val imageReadyColor = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> HuangguoColors.MangoGold
        imageConfig.providerType == ImageProviderType.COMFYUI ->
            if (imageConfig.isReadyForRemote()) HuangguoColors.EmeraldDone else HuangguoColors.FlameOrange
        imageConfig.isReadyForRemote() -> HuangguoColors.EmeraldDone
        else -> HuangguoColors.FlameOrange
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "漫画绘图模型（角色 / 场景参考图 · 分格重绘）",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = imageReadyBadge,
                color = imageReadyColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(imageReadyColor.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Text(
            text = "用于漫画分格、角色与场景参考图和蒙版局部重绘。云端绘图需要 API Key，没有 Key 时可选择「本地演练画稿」。",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ImageProviderType.entries.forEach { p ->
                val active = p == imgProvider
                Text(
                    text = when (p) {
                        ImageProviderType.OPENAI_COMPAT -> "Seedream/Flux (OpenAI兼容)"
                        ImageProviderType.DASHSCOPE_WANX_IMG -> "通义万相生图"
                        ImageProviderType.COMFYUI -> "ComfyUI 工作流"
                        ImageProviderType.LOCAL_KEYFRAME -> "本地演练画稿"
                    },
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable {
                            credential.moveTo(p.defaultBaseUrl, p)
                            if (p != imgProvider) {
                                useImageArray = false
                                magpie = false
                                useEditsDirectUpload = false
                                maxReferenceImages = ImageModelConfig.DEFAULT_CLOUD_REFERENCE_LIMIT
                            }
                            imgProvider = p
                            imgBaseUrl = p.defaultBaseUrl
                            imgModel = p.defaultModel
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
        if (imgProvider == ImageProviderType.COMFYUI) {
            OutlinedTextField(
                value = imgBaseUrl,
                onValueChange = { credential.moveTo(it, imgProvider); imgBaseUrl = it },
                label = { Text("ComfyUI 服务地址（如 http://127.0.0.1:8188）") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = imgModel,
                onValueChange = { imgModel = it },
                label = { Text("默认底模 Checkpoint（如 sd_xl_base_1.0.safetensors，可留空）") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = credential.forConnection(imgBaseUrl, imgProvider),
                    onValueChange = { credential.edit(imgBaseUrl, it, imgProvider) },
                    label = { Text("Bearer Token（选填）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1.5f)
                )
                OutlinedTextField(
                    value = costPerCallText,
                    onValueChange = { raw ->
                        costPerCallText = raw
                        if (raw.isBlank()) {
                            comfyUi = comfyUi.copy(costPerCallCny = 0.0)
                        } else {
                            raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                                comfyUi = comfyUi.copy(costPerCallCny = it)
                            }
                        }
                    },
                    label = { Text("单张成本 ¥") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    colors = hubFieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            Text("出图分辨率 (自动按 8 像素对齐)", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("768x1024", "832x1216", "1024x1024", "1216x832").forEach { presetSize ->
                    val selected = imgSize.equals(presetSize, ignoreCase = true)
                    Text(
                        text = presetSize,
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { imgSize = presetSize }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            OutlinedTextField(
                value = imgSize,
                onValueChange = { imgSize = it },
                label = { Text("自定义分辨率 (如 832x1216)") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            ComfyUiConfigSection(
                draftMemory = draftMemory,
                config = comfyUi,
                onChange = { comfyUi = it },
                onNotice = onNotice
            )
        } else if (imgProvider != ImageProviderType.LOCAL_KEYFRAME) {
            OutlinedTextField(
                value = imgModel,
                onValueChange = { imgModel = it },
                label = { Text("绘图 Model ID") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = credential.forConnection(imgBaseUrl, imgProvider),
                onValueChange = { credential.edit(imgBaseUrl, it, imgProvider) },
                label = { Text("绘图 API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text("出图分辨率 (漫画竖屏推荐 720x1280 / 1024x1792)", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf("720x1280", "1024x1792", "1080x1920", "1024x1024").forEach { presetSize ->
                    val selected = imgSize.equals(presetSize, ignoreCase = true)
                    Text(
                        text = presetSize,
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { imgSize = presetSize }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            AdvancedConnectionParamsSection(
                summaryHint = buildString {
                    append("自定义端点：$imgBaseUrl · 分辨率：$imgSize")
                    if (imgProvider == ImageProviderType.OPENAI_COMPAT && useEditsDirectUpload) {
                        append(if (maxReferenceImages == 0) " · 纯文生图" else " · /images/edits 直传(${maxReferenceImages}张)")
                    }
                }
            ) {
                OutlinedTextField(
                    value = imgBaseUrl,
                    onValueChange = { credential.moveTo(it, imgProvider); imgBaseUrl = it },
                    label = { Text("绘图 Base URL") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                if (imgProvider == ImageProviderType.OPENAI_COMPAT) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Magpie 生图网关", Modifier.weight(1f), color = HuangguoColors.TextPrimary)
                        Switch(checked = magpie, onCheckedChange = { enabled ->
                            magpie = enabled
                            if (enabled) {
                                useEditsDirectUpload = true
                                useImageArray = false
                            }
                        })
                    }
                    if (magpie) Text("支持 1K / 2K / 4K 或宽x高。GPT Image 使用原生蒙版，Seedream 和路由别名使用参考重绘。种子仅作本地记录。",
                        fontSize = 11.sp, color = HuangguoColors.TextMuted)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("参考图走 /images/edits 直传（免图床）", Modifier.weight(1f), color = HuangguoColors.TextPrimary)
                        Switch(
                            checked = useEditsDirectUpload,
                            enabled = !magpie,
                            onCheckedChange = { enabled ->
                                useEditsDirectUpload = enabled
                                if (enabled) useImageArray = false
                            }
                        )
                    }
                    Text(
                        "只支持文生图的模型：开启直传并选择「纯文生图（0 张）」，普通生图仅发 /images/generations JSON。上限大于 0 且有参考图时，直传会向 /images/edits 发送 multipart 文件，省略 seed；仅接受 JSON 的编辑接口不兼容。",
                        fontSize = 11.sp,
                        color = HuangguoColors.TextMuted
                    )
                    if (useEditsDirectUpload) {
                        Text(
                            "直传参考图上限（${maxReferenceImages} 张）",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(0, 2, 3, 4, 5, 6, 8, 10).forEach { count ->
                                val selected = maxReferenceImages == count
                                Text(
                                    text = if (count == 0) "纯文生图（0 张）" else "${count} 张",
                                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                                        .clickable { maxReferenceImages = count }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("多图使用 image 数组", Modifier.weight(1f), color = HuangguoColors.TextPrimary)
                            Switch(checked = useImageArray, onCheckedChange = { useImageArray = it })
                        }
                        Text("默认用 image 传首图，image_urls 传全部图片。仅当供应商要求 image 数组时开启。单图保持原格式，多图可能按张计费。",
                            fontSize = 11.sp, color = HuangguoColors.TextMuted)
                    }
                }
                OutlinedTextField(
                    value = imgSize,
                    onValueChange = { imgSize = it },
                    label = { Text("自定义分辨率 (如 720x1280)") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (imgProvider != ImageProviderType.LOCAL_KEYFRAME) {
            Text(
                text = "最大并发数（${maxConcurrency} 路）",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(1, 2, 4, 8, 12, 16, 24, 32, ImageModelConfig.MAX_CONCURRENCY_LIMIT).forEach { count ->
                    val selected = maxConcurrency == count
                    Text(
                        text = if (count == 1) "1 (串行)" else "${count} 路",
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable {
                                maxConcurrency = count
                                maxConcurrencyText = count.toString()
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            OutlinedTextField(
                value = maxConcurrencyText,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(6)
                    if (digits.isEmpty()) {
                        maxConcurrencyText = ""
                    } else {
                        val parsed = digits.toIntOrNull() ?: ImageModelConfig.MAX_CONCURRENCY_LIMIT
                        val clamped = parsed.coerceIn(1, ImageModelConfig.MAX_CONCURRENCY_LIMIT)
                        maxConcurrency = clamped
                        maxConcurrencyText = clamped.toString()
                    }
                },
                label = { Text("自定义最大并发数 (1-${ImageModelConfig.MAX_CONCURRENCY_LIMIT})") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "批量分镜、失败重试、角色场景定妆及漫画分格绘制同时发出的最大请求数（默认 2，最高 ${ImageModelConfig.MAX_CONCURRENCY_LIMIT}；保存后会同步到导演绘图槽位）。",
                fontSize = 11.sp,
                color = HuangguoColors.TextMuted
            )
            Text(
                text = "失败自动重试次数（${maxRetries} 次）",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                (0..ImageModelConfig.MAX_RETRIES_LIMIT).forEach { count ->
                    val selected = maxRetries == count
                    Text(
                        text = if (count == 0) "不重试" else "${count} 次",
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { maxRetries = count }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            Text(
                text = "仅对 429 限流、503 繁忙、建连前网络失败及图片下载抖动退避重试（不会重复提交结果未决的付费请求）。",
                fontSize = 11.sp,
                color = HuangguoColors.TextMuted
            )
            Text(
                text = "连续生图失败中断阈值（${maxConsecutiveFailures} 次）",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                (1..ImageModelConfig.MAX_CONSECUTIVE_FAILURES_LIMIT).forEach { count ->
                    val selected = maxConsecutiveFailures == count
                    Text(
                        text = "${count} 次",
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .clickable { maxConsecutiveFailures = count }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            Text(
                text = "按绘图模型设置计数；单张图片失败后继续批次，连续失败达到阈值才停止新请求。此设置与导演绘图槽位同步。",
                fontSize = 11.sp,
                color = HuangguoColors.TextMuted
            )
        }
        MangoGradientButton(
            text = "保存绘图配置",
            onClick = {
                val trimmedUrl = imgBaseUrl.trim()
                val trimmedModel = imgModel.trim()
                val workflowErr = if (imgProvider == ImageProviderType.COMFYUI && comfyUi.workflowJson.isNotBlank()) {
                    ComfyUiWorkflowBuilder.inspectWorkflow(comfyUi.workflowJson).exceptionOrNull()
                } else null
                when {
                    imgProvider != ImageProviderType.LOCAL_KEYFRAME && !isValidHttpUrl(trimmedUrl) ->
                        onNotice("绘图 Base URL 必须以 http:// 或 https:// 开头")
                    imgProvider == ImageProviderType.COMFYUI && workflowErr != null ->
                        onNotice("工作流模板校验失败：${workflowErr.message ?: "请检查 API 格式 JSON"}")
                    imgProvider != ImageProviderType.LOCAL_KEYFRAME && imgProvider != ImageProviderType.COMFYUI && trimmedModel.isBlank() ->
                        onNotice("绘图 Model ID 不能为空")
                    imgProvider != ImageProviderType.LOCAL_KEYFRAME && maxConcurrencyText.isBlank() ->
                        onNotice("最大并发数不能为空")
                    else -> onSaveImage(draft)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("绘图", draft, onProbeImageConnectivity)
    }
}

@Composable
internal fun ImageHostConfigCard(
    draftMemory: ModelHubDraftMemory,
    imageHostConfig: ImageHostConfig,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null
) {
    var hostMode by draftMemory.state("imageHost.mode", imageHostConfig) { imageHostConfig.mode }
    var hostUploadUrl by draftMemory.state("imageHost.uploadUrl", imageHostConfig) { imageHostConfig.uploadUrl }
    val credential = draftMemory.state("imageHost.credential", imageHostConfig) {
        ConnectionCredential(imageHostConfig.uploadUrl, imageHostConfig.apiKey, imageHostConfig.mode)
    }.value
    var hostPublicUrlOverride by draftMemory.state("imageHost.publicUrlOverride", imageHostConfig) {
        imageHostConfig.publicUrlOverride
    }
    val hostKey = credential.forConnection(hostUploadUrl, hostMode)
    val sameHost = hostMode == imageHostConfig.mode && hostUploadUrl.trim() == imageHostConfig.uploadUrl.trim()
    val draft = (if (sameHost) imageHostConfig else ImageHostConfig()).copy(
        mode = hostMode, uploadUrl = if (hostMode == ImageHostMode.LITTERBOX_FREE) "" else hostUploadUrl.trim(),
        apiKey = if (hostMode == ImageHostMode.CUSTOM_MULTIPART) hostKey.trim() else "",
        publicUrlOverride = if (hostMode == ImageHostMode.PRESIGNED_PUT) hostPublicUrlOverride.trim() else ""
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("图床（参考图、蒙版与漫画分格）", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                ImageHostMode.LITTERBOX_FREE to "免配置免费图床(24h)",
                ImageHostMode.PRESIGNED_PUT to "OSS·COS预签名PUT",
                ImageHostMode.CUSTOM_MULTIPART to "自定义Multipart"
            ).forEach { (mode, label) ->
                val active = mode == hostMode
                Text(
                    text = label,
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = !active) {
                            hostMode = mode
                            hostUploadUrl = ""
                            hostPublicUrlOverride = ""
                            credential.moveTo("", mode)
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        when (hostMode) {
            ImageHostMode.LITTERBOX_FREE -> {
                Text(
                    text = "无需填写 URL 或 API Key。需要图片链接时，参考图、蒙版或分格图会上传到第三方免费图床。链接在 24 小时内可通过公网访问，请勿上传敏感图片。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp
                )
            }
            ImageHostMode.PRESIGNED_PUT -> {
                OutlinedTextField(
                    value = hostUploadUrl,
                    onValueChange = {
                        if (hostUploadUrl.trim() != it.trim()) hostPublicUrlOverride = ""
                        credential.moveTo(it, hostMode)
                        hostUploadUrl = it
                    },
                    label = { Text("预签名 PUT URL") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                AdvancedConnectionParamsSection(
                    summaryHint = if (hostPublicUrlOverride.isBlank()) "公网访问 URL（留空自动去参）" else "公网覆盖：$hostPublicUrlOverride"
                ) {
                    OutlinedTextField(
                        value = hostPublicUrlOverride,
                        onValueChange = { hostPublicUrlOverride = it },
                        label = { Text("公网访问 URL（留空自动去参）") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            ImageHostMode.CUSTOM_MULTIPART -> {
                OutlinedTextField(
                    value = hostUploadUrl,
                    onValueChange = { credential.moveTo(it, hostMode); hostUploadUrl = it },
                    label = { Text("图床上传 URL (用于本地参考图/蒙版转公网URL)") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                AdvancedConnectionParamsSection(
                    summaryHint = if (hostKey.isBlank()) "鉴权 Key（选填）" else "已配置图床 API Key"
                ) {
                    OutlinedTextField(
                        value = hostKey,
                        onValueChange = { credential.edit(hostUploadUrl, it, hostMode) },
                        label = { Text("图床 API Key (选填)") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        MangoGradientButton(
            text = "保存图床配置",
            onClick = {
                val trimmedHostUrl = hostUploadUrl.trim()
                val trimmedPublicUrl = hostPublicUrlOverride.trim()
                when (hostMode) {
                    ImageHostMode.LITTERBOX_FREE -> {
                        onSaveImageHost(draft)
                    }
                    ImageHostMode.PRESIGNED_PUT -> {
                        if (!isValidHttpUrl(trimmedHostUrl)) {
                            onNotice("预签名 PUT URL 必须以 http:// 或 https:// 开头")
                        } else if (trimmedPublicUrl.isNotBlank() && !isValidHttpUrl(trimmedPublicUrl)) {
                            onNotice("公网访问 URL 必须以 http:// 或 https:// 开头")
                        } else {
                            onSaveImageHost(draft)
                        }
                    }
                    ImageHostMode.CUSTOM_MULTIPART -> {
                        if (hostKey.isNotBlank() && trimmedHostUrl.isBlank()) {
                            onNotice("已填写图床 API Key 时，上传 URL 不能为空")
                        } else if (trimmedHostUrl.isNotBlank() && !isValidHttpUrl(trimmedHostUrl)) {
                            onNotice("图床上传 URL 必须以 http:// 或 https:// 开头")
                        } else {
                            onSaveImageHost(draft)
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("图床", draft, onProbeImageHostConnectivity)
    }
}
