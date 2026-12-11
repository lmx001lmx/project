package com.huangguo.drama.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun hubFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

@Composable
internal fun AdvancedConnectionParamsSection(
    summaryHint: String = "",
    initiallyExpanded: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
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
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Text(
                    text = "高级连接参数",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (!expanded && summaryHint.isNotBlank()) {
                    Text(
                        text = summaryHint,
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = if (expanded) "收起" else "展开",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content
            )
        }
    }
}

@Composable
internal fun ConnectivityProbeButton(
    idleLabel: String,
    probingLabel: String,
    isProbing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isProbing) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
            .border(
                1.dp,
                if (isProbing) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                RoundedCornerShape(12.dp)
            )
            .clickable(enabled = !isProbing, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = if (isProbing) probingLabel else idleLabel,
            color = if (isProbing) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun VideoProviderCard(
    cfg: VideoModelConfig,
    isDefault: Boolean,
    isTesting: Boolean,
    onSetDefault: () -> Unit,
    onEdit: () -> Unit,
    onTest: () -> Unit
) {
    val isReady = cfg.isReadyForRemote()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (isDefault) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                RoundedCornerShape(16.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.MangoAmber)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = cfg.providerType.displayName,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            if (isDefault) {
                Text(
                    text = "当前默认",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.MangoGold)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        Text(cfg.providerType.description, color = HuangguoColors.TextSecondary, fontSize = 12.sp)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceDark)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "模型：${cfg.modelName}",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "端点：${cfg.baseUrl}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (cfg.providerType.requiresApiKey) {
                Text(
                    text = "Key: ${cfg.maskedKey()}",
                    color = if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!isDefault) {
                Text(
                    text = "设为默认",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.SurfaceElevated)
                        .clickable(onClick = onSetDefault)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                    .clickable(onClick = onEdit)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(HuangguoIcons.Key, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(5.dp))
                Text("配置 Key / 模型", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                text = if (isTesting) "测试中..." else "测试连通",
                color = if (isTesting) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isTesting) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                    .clickable(enabled = !isTesting, onClick = onTest)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
internal fun ImageAndHostTab(
    imageConfig: ImageModelConfig,
    imageHostConfig: ImageHostConfig,
    onSaveImage: (ImageModelConfig) -> Unit,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageConnectivity: (suspend () -> Result<String>)? = null,
    onProbeImageHostConnectivity: (suspend () -> Result<String>)? = null
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "image_model_card") {
            ImageModelConfigCard(
                imageConfig = imageConfig,
                onSaveImage = onSaveImage,
                onNotice = onNotice,
                onProbeImageConnectivity = onProbeImageConnectivity
            )
        }
        item(key = "image_host_card") {
            ImageHostConfigCard(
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
    imageConfig: ImageModelConfig,
    onSaveImage: (ImageModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingImage by remember { mutableStateOf(false) }
    var imgProvider by remember(imageConfig) { mutableStateOf(imageConfig.providerType) }
    var imgBaseUrl by remember(imageConfig) { mutableStateOf(imageConfig.baseUrl) }
    var imgModel by remember(imageConfig) { mutableStateOf(imageConfig.modelName) }
    var imgKey by remember(imageConfig) { mutableStateOf(imageConfig.apiKey) }
    var imgSize by remember(imageConfig) { mutableStateOf(imageConfig.size.ifBlank { "720x1280" }) }

    val imageReadyBadge = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> "本地关键帧兜底"
        imageConfig.apiKey.isNotBlank() -> "云端生图已配置"
        else -> "待填 API Key"
    }
    val imageReadyColor = when {
        imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME -> HuangguoColors.MangoGold
        imageConfig.apiKey.isNotBlank() -> HuangguoColors.EmeraldDone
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
                text = "分镜文生图关键帧模型 (T2I → I2V)",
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
            text = "用于角色定妆照、场景概念图与分镜首帧生成；未填写 Key 时自动降级本地演练关键帧。",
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
                        ImageProviderType.LOCAL_KEYFRAME -> "本地关键帧"
                    },
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable {
                            imgProvider = p
                            imgBaseUrl = p.defaultBaseUrl
                            imgModel = p.defaultModel
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
        if (imgProvider != ImageProviderType.LOCAL_KEYFRAME) {
            OutlinedTextField(
                value = imgModel,
                onValueChange = { imgModel = it },
                label = { Text("文生图 Model ID") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = imgKey,
                onValueChange = { imgKey = it },
                label = { Text("文生图 API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Text("出图分辨率 (9:16 竖屏推荐 720x1280 / 1024x1792)", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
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
                summaryHint = "自定义端点：$imgBaseUrl · 分辨率：$imgSize"
            ) {
                OutlinedTextField(
                    value = imgBaseUrl,
                    onValueChange = { imgBaseUrl = it },
                    label = { Text("文生图 Base URL") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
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
        MangoGradientButton(
            text = "保存文生图配置",
            onClick = {
                val trimmedUrl = imgBaseUrl.trim()
                val trimmedModel = imgModel.trim()
                val trimmedSize = imgSize.trim().ifBlank { "720x1280" }
                if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && !isValidHttpUrl(trimmedUrl)) {
                    onNotice("文生图 Base URL 必须以 http:// 或 https:// 开头")
                } else if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && trimmedModel.isBlank()) {
                    onNotice("文生图 Model ID 不能为空")
                } else {
                    onSaveImage(
                        imageConfig.copy(
                            providerType = imgProvider,
                            baseUrl = trimmedUrl,
                            modelName = trimmedModel,
                            apiKey = imgKey.trim(),
                            size = trimmedSize
                        )
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        ConnectivityProbeButton(
            idleLabel = "测试生图连通性",
            probingLabel = "生图连通性测试中...",
            isProbing = isProbingImage,
            onClick = {
                val probe = onProbeImageConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入生图连通性探测服务")
                } else {
                    scope.launch {
                        isProbingImage = true
                        onNotice("正在测试文生图模型连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("生图连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("生图连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("生图连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingImage = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun ImageHostConfigCard(
    imageHostConfig: ImageHostConfig,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageHostConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingImageHost by remember { mutableStateOf(false) }
    var hostMode by remember(imageHostConfig) { mutableStateOf(imageHostConfig.mode) }
    var hostUploadUrl by remember(imageHostConfig) { mutableStateOf(imageHostConfig.uploadUrl) }
    var hostKey by remember(imageHostConfig) { mutableStateOf(imageHostConfig.apiKey) }
    var hostPublicUrlOverride by remember(imageHostConfig) { mutableStateOf(imageHostConfig.publicUrlOverride) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("图床上传网关 (本地首尾帧 / 干声公网直传)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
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
                        .clickable { hostMode = mode }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        when (hostMode) {
            ImageHostMode.LITTERBOX_FREE -> {
                Text(
                    text = "免 Key 开箱即用：自动上传本地首尾帧/参考图与干声至免费临时图床（24小时有效），无需填写 URL 或 API Key，直接点击下方保存即可启用。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp
                )
            }
            ImageHostMode.PRESIGNED_PUT -> {
                OutlinedTextField(
                    value = hostUploadUrl,
                    onValueChange = { hostUploadUrl = it },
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
                    onValueChange = { hostUploadUrl = it },
                    label = { Text("图床上传 URL (用于本地首尾帧转公网URL)") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                AdvancedConnectionParamsSection(
                    summaryHint = if (hostKey.isBlank()) "鉴权 Key（选填）" else "已配置图床 API Key"
                ) {
                    OutlinedTextField(
                        value = hostKey,
                        onValueChange = { hostKey = it },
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
                        onSaveImageHost(
                            imageHostConfig.copy(
                                mode = ImageHostMode.LITTERBOX_FREE,
                                uploadUrl = trimmedHostUrl,
                                apiKey = hostKey.trim(),
                                publicUrlOverride = trimmedPublicUrl
                            )
                        )
                        onNotice("已启用免配置免费图床(24h)")
                    }
                    ImageHostMode.PRESIGNED_PUT -> {
                        if (!isValidHttpUrl(trimmedHostUrl)) {
                            onNotice("预签名 PUT URL 必须以 http:// 或 https:// 开头")
                        } else if (trimmedPublicUrl.isNotBlank() && !isValidHttpUrl(trimmedPublicUrl)) {
                            onNotice("公网访问 URL 必须以 http:// 或 https:// 开头")
                        } else {
                            onSaveImageHost(
                                imageHostConfig.copy(
                                    mode = ImageHostMode.PRESIGNED_PUT,
                                    uploadUrl = trimmedHostUrl,
                                    apiKey = hostKey.trim(),
                                    publicUrlOverride = trimmedPublicUrl
                                )
                            )
                            onNotice("OSS/COS 预签名 PUT 图床配置已保存")
                        }
                    }
                    ImageHostMode.CUSTOM_MULTIPART -> {
                        if (trimmedHostUrl.isNotBlank() && !isValidHttpUrl(trimmedHostUrl)) {
                            onNotice("图床上传 URL 必须以 http:// 或 https:// 开头")
                        } else {
                            onSaveImageHost(
                                imageHostConfig.copy(
                                    mode = ImageHostMode.CUSTOM_MULTIPART,
                                    uploadUrl = trimmedHostUrl,
                                    apiKey = hostKey.trim(),
                                    publicUrlOverride = trimmedPublicUrl
                                )
                            )
                            onNotice("自定义 Multipart 图床配置已保存")
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        ConnectivityProbeButton(
            idleLabel = "测试图床连通性",
            probingLabel = "图床连通性测试中...",
            isProbing = isProbingImageHost,
            onClick = {
                val probe = onProbeImageHostConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入图床连通性探测服务")
                } else {
                    scope.launch {
                        isProbingImageHost = true
                        onNotice("正在测试图床连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("图床连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("图床连通性失败：${err.message ?: "请检查图床地址或网络连接"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("图床连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingImageHost = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun LlmProviderConfigCard(
    llmConfig: LlmModelConfig,
    onSaveLlm: (LlmModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeLlmConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingLlm by remember { mutableStateOf(false) }
    var baseUrl by remember(llmConfig) { mutableStateOf(llmConfig.baseUrl) }
    var modelName by remember(llmConfig) { mutableStateOf(llmConfig.modelName) }
    var apiKey by remember(llmConfig) { mutableStateOf(llmConfig.apiKey) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(HuangguoIcons.CloudQueue, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("剧本与分镜编剧模型 (OpenAI 兼容接口)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        }
        OutlinedTextField(
            value = modelName,
            onValueChange = { modelName = it },
            label = { Text("Model ID (如 deepseek-chat / qwen-plus)") },
            singleLine = true,
            colors = hubFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it },
            label = { Text("API Key (未填则自动用本地爽剧节拍引擎)") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            colors = hubFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        AdvancedConnectionParamsSection(
            summaryHint = "Base URL：$baseUrl"
        ) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }
        MangoGradientButton(
            text = "保存编剧大模型配置",
            onClick = {
                val trimmedUrl = baseUrl.trim()
                val trimmedModel = modelName.trim()
                if (trimmedUrl.isNotBlank() && !isValidHttpUrl(trimmedUrl)) {
                    onNotice("编剧模型 Base URL 必须以 http:// 或 https:// 开头")
                } else if (apiKey.trim().isNotBlank() && (trimmedUrl.isBlank() || trimmedModel.isBlank())) {
                    onNotice("填写 API Key 时必须同时填写 Base URL 和 Model ID")
                } else {
                    onSaveLlm(llmConfig.copy(baseUrl = trimmedUrl, modelName = trimmedModel, apiKey = apiKey.trim()))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        ConnectivityProbeButton(
            idleLabel = "测试编剧连通性",
            probingLabel = "编剧连通性测试中...",
            isProbing = isProbingLlm,
            onClick = {
                val probe = onProbeLlmConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入编剧模型连通性探测服务")
                } else {
                    scope.launch {
                        isProbingLlm = true
                        onNotice("正在测试编剧模型连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("编剧连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("编剧连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("编剧连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingLlm = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun TtsProviderConfigCard(
    ttsConfig: TtsModelConfig,
    onSaveTts: (TtsModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeTtsConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingTts by remember { mutableStateOf(false) }
    var ttsProvider by remember(ttsConfig) { mutableStateOf(ttsConfig.providerType) }
    var ttsBaseUrl by remember(ttsConfig) { mutableStateOf(ttsConfig.baseUrl) }
    var ttsModel by remember(ttsConfig) { mutableStateOf(ttsConfig.modelName) }
    var ttsKey by remember(ttsConfig) { mutableStateOf(ttsConfig.apiKey) }
    var ttsVoice by remember(ttsConfig) { mutableStateOf(ttsConfig.defaultVoiceId) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("分角色情感配音 TTS (MiniMax / 百炼 CosyVoice / Fish Speech / OpenAI)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TtsProviderType.entries.forEach { p ->
                val active = p == ttsProvider
                Text(
                    text = when (p) {
                        TtsProviderType.MINIMAX_TTS -> "MiniMax Speech-02"
                        TtsProviderType.DASHSCOPE_COSYVOICE -> "百炼 CosyVoice"
                        TtsProviderType.OPENAI_COMPAT_TTS -> "OpenAI兼容"
                        TtsProviderType.FISH_SPEECH -> "Fish Speech"
                        TtsProviderType.LOCAL_SYNTH_TTS -> "本地WAV兜底"
                    },
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable {
                            ttsProvider = p
                            ttsBaseUrl = p.defaultBaseUrl
                            ttsModel = p.defaultModel
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS) {
            OutlinedTextField(
                value = ttsModel,
                onValueChange = { ttsModel = it },
                label = { Text("TTS Model") },
                singleLine = true,
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = ttsKey,
                onValueChange = { ttsKey = it },
                label = { Text("TTS API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            AdvancedConnectionParamsSection(
                summaryHint = "端点：$ttsBaseUrl · 默认音色：${ttsVoice.ifBlank { "自动" }}"
            ) {
                OutlinedTextField(
                    value = ttsBaseUrl,
                    onValueChange = { ttsBaseUrl = it },
                    label = { Text("TTS Base URL") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = ttsVoice,
                    onValueChange = { ttsVoice = it },
                    label = { Text("默认音色 ID") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        MangoGradientButton(
            text = "保存配音 TTS 配置",
            onClick = {
                val trimmedUrl = ttsBaseUrl.trim()
                val trimmedModel = ttsModel.trim()
                if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS && !isValidHttpUrl(trimmedUrl)) {
                    onNotice("TTS Base URL 必须以 http:// 或 https:// 开头")
                } else if (ttsProvider != TtsProviderType.LOCAL_SYNTH_TTS && trimmedModel.isBlank()) {
                    onNotice("TTS Model 不能为空")
                } else {
                    onSaveTts(ttsConfig.copy(providerType = ttsProvider, baseUrl = trimmedUrl, modelName = trimmedModel, apiKey = ttsKey.trim(), defaultVoiceId = ttsVoice.trim()))
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        ConnectivityProbeButton(
            idleLabel = "测试配音连通性",
            probingLabel = "配音连通性测试中...",
            isProbing = isProbingTts,
            onClick = {
                val probe = onProbeTtsConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入配音连通性探测服务")
                } else {
                    scope.launch {
                        isProbingTts = true
                        onNotice("正在测试配音模型连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("配音连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("配音连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("配音连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingTts = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun LipSyncProviderConfigCard(
    lipSyncConfig: LipSyncModelConfig,
    onSaveLipSync: (LipSyncModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeLipSyncConnectivity: (suspend () -> Result<String>)? = null
) {
    val scope = rememberCoroutineScope()
    var isProbingLipSync by remember { mutableStateOf(false) }
    var lipProvider by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.providerType) }
    var lipBaseUrl by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.baseUrl) }
    var lipKey by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.apiKey) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("对口型 (Lip-Sync)", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LipSyncProviderType.entries.forEach { p ->
                val active = p == lipProvider
                Text(
                    text = when (p) {
                        LipSyncProviderType.KLING_LIPSYNC -> "可灵口型"
                        LipSyncProviderType.MUSETALK_COMPAT -> "MuseTalk 1.5"
                        LipSyncProviderType.FAL_LATENTSYNC -> "LatentSync"
                        LipSyncProviderType.DISABLED -> "关闭"
                    },
                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable {
                            lipProvider = p
                            lipBaseUrl = p.defaultBaseUrl
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (lipProvider != LipSyncProviderType.DISABLED) {
            OutlinedTextField(
                value = lipKey,
                onValueChange = { lipKey = it },
                label = {
                    Text(
                        if (lipProvider == LipSyncProviderType.FAL_LATENTSYNC) {
                            "fal.ai API Key（支持 key_id:key_secret 或 Bearer Key）"
                        } else {
                            "对口型 API Key（支持可灵 / MuseTalk / fal.ai Key）"
                        }
                    )
                },
                placeholder = {
                    Text(
                        if (lipProvider == LipSyncProviderType.FAL_LATENTSYNC) {
                            "输入 fal.ai API Key"
                        } else {
                            "输入对应服务 API Key"
                        }
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                colors = hubFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            AdvancedConnectionParamsSection(
                summaryHint = "对口型端点：$lipBaseUrl"
            ) {
                OutlinedTextField(
                    value = lipBaseUrl,
                    onValueChange = { lipBaseUrl = it },
                    label = { Text("对口型 Base URL") },
                    singleLine = true,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        MangoGradientButton(
            text = "保存对口型配置",
            onClick = {
                val trimmedLipUrl = lipBaseUrl.trim()
                if (lipProvider != LipSyncProviderType.DISABLED && !isValidHttpUrl(trimmedLipUrl)) {
                    onNotice("对口型 Base URL 必须以 http:// 或 https:// 开头")
                } else {
                    onSaveLipSync(lipSyncConfig.copy(providerType = lipProvider, baseUrl = trimmedLipUrl, apiKey = lipKey.trim()))
                    onNotice("对口型配置已保存")
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        ConnectivityProbeButton(
            idleLabel = "测试口型连通性",
            probingLabel = "口型连通性测试中...",
            isProbing = isProbingLipSync,
            onClick = {
                val probe = onProbeLipSyncConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入口型连通性探测服务")
                } else {
                    scope.launch {
                        isProbingLipSync = true
                        onNotice("正在测试对口型引擎连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("口型连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("口型连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("口型连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingLipSync = false
                        }
                    }
                }
            }
        )
    }
}

@Composable
internal fun ProviderEditDialog(
    config: VideoModelConfig,
    onDismiss: () -> Unit,
    onSave: (VideoModelConfig) -> Unit
) {
    val providerKey = config.providerType.id
    var baseUrl by remember(providerKey) { mutableStateOf(config.baseUrl) }
    var modelName by remember(providerKey) { mutableStateOf(config.modelName) }
    var apiKey by remember(providerKey) { mutableStateOf(config.apiKey) }
    var secondaryKey by remember(providerKey) { mutableStateOf(config.secondaryKey) }
    var resolution by remember(providerKey) { mutableStateOf(config.defaultResolution) }
    var showSecret by remember(providerKey) { mutableStateOf(false) }
    var validationError by remember(providerKey) { mutableStateOf<String?>(null) }

    var submitPath by remember(providerKey) { mutableStateOf(config.customTemplate.submitPath) }
    var pollPath by remember(providerKey) { mutableStateOf(config.customTemplate.pollPathTemplate) }
    var bodyTemplate by remember(providerKey) { mutableStateOf(config.customTemplate.requestBodyTemplate) }
    var taskIdPath by remember(providerKey) { mutableStateOf(config.customTemplate.taskIdPath) }
    var statusPath by remember(providerKey) { mutableStateOf(config.customTemplate.statusPath) }
    var videoUrlPath by remember(providerKey) { mutableStateOf(config.customTemplate.videoUrlPath) }

    BackHandler { onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onDismiss() }
            .padding(horizontal = 18.dp, vertical = 24.dp)
            .imePadding(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = HuangguoColors.SurfaceDark,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {}
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(config.providerType.displayName, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("API Base URL") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = modelName,
                        onValueChange = { modelName = it },
                        label = { Text("模型名称 / 接入点 ID") },
                        singleLine = true,
                        colors = hubFieldColors(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (config.providerType.requiresApiKey) {
                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = {
                                Text(
                                    if (config.providerType == VideoProviderType.KLING) "API Token 或 AccessKey" else "API Key (Bearer)"
                                )
                            },
                            singleLine = true,
                            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { showSecret = !showSecret }) {
                                    Icon(
                                        imageVector = if (showSecret) HuangguoIcons.VisibilityOff else HuangguoIcons.Visibility,
                                        contentDescription = if (showSecret) "隐藏 API Key" else "显示 API Key",
                                        tint = HuangguoColors.TextMuted
                                    )
                                }
                            },
                            colors = hubFieldColors(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    val advancedHint = buildString {
                        append("默认分辨率：$resolution")
                        if (config.providerType == VideoProviderType.KLING) append(" · JWT SecretKey")
                        if (config.providerType == VideoProviderType.CUSTOM_REST) append(" · REST 映射模板")
                    }
                    AdvancedConnectionParamsSection(summaryHint = advancedHint) {
                        if (config.providerType == VideoProviderType.KLING) {
                            OutlinedTextField(
                                value = secondaryKey,
                                onValueChange = { secondaryKey = it },
                                label = { Text("SecretKey (可选，填写后自动JWT签名)") },
                                singleLine = true,
                                visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                                colors = hubFieldColors(),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("720p", "1080p").forEach { res ->
                                val active = resolution == res
                                Text(
                                    text = res,
                                    color = if (active) Color.White else HuangguoColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .clickable { resolution = res }
                                        .padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }

                        if (config.providerType == VideoProviderType.CUSTOM_REST) {
                            Text("自定义 REST 模板映射", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            OutlinedTextField(value = submitPath, onValueChange = { submitPath = it }, label = { Text("提交路径 (如 /v1/videos)") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = pollPath, onValueChange = { pollPath = it }, label = { Text("轮询路径 ({{task_id}})") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = bodyTemplate, onValueChange = { bodyTemplate = it }, label = { Text("请求 JSON 模板") }, minLines = 3, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = taskIdPath, onValueChange = { taskIdPath = it }, label = { Text("TaskId JSON路径") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = statusPath, onValueChange = { statusPath = it }, label = { Text("Status JSON路径") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                            OutlinedTextField(value = videoUrlPath, onValueChange = { videoUrlPath = it }, label = { Text("VideoUrl JSON路径") }, singleLine = true, colors = hubFieldColors(), modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (!validationError.isNullOrBlank()) {
                        Text(
                            text = validationError.orEmpty(),
                            color = HuangguoColors.CrimsonHot,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
                    TextButton(onClick = {
                        val trimmedUrl = baseUrl.trim()
                        val trimmedModel = modelName.trim()
                        val isRemote = config.providerType != VideoProviderType.LOCAL_DEMO
                        when {
                            isRemote && !isValidHttpUrl(trimmedUrl) -> {
                                validationError = "API Base URL 必须以 http:// 或 https:// 开头"
                            }
                            isRemote && trimmedModel.isBlank() -> {
                                validationError = "模型名称 / 接入点 ID 不能为空"
                            }
                            config.providerType == VideoProviderType.CUSTOM_REST &&
                                (submitPath.isBlank() || pollPath.isBlank() || bodyTemplate.isBlank()) -> {
                                validationError = "自定义网关的提交路径、轮询路径和请求模板不能为空"
                            }
                            else -> {
                                validationError = null
                                onSave(
                                    config.copy(
                                        baseUrl = trimmedUrl,
                                        modelName = trimmedModel,
                                        apiKey = apiKey.trim(),
                                        secondaryKey = secondaryKey.trim(),
                                        defaultResolution = resolution,
                                        customTemplate = config.customTemplate.copy(
                                            submitPath = submitPath.trim(),
                                            pollPathTemplate = pollPath.trim(),
                                            requestBodyTemplate = bodyTemplate,
                                            taskIdPath = taskIdPath.trim(),
                                            statusPath = statusPath.trim(),
                                            videoUrlPath = videoUrlPath.trim()
                                        )
                                    )
                                )
                            }
                        }
                    }) {
                        Text("保存配置", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}
