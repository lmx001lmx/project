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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ImageAndHostTab(
    imageConfig: ImageModelConfig,
    imageHostConfig: ImageHostConfig,
    onSaveImage: (ImageModelConfig) -> Unit,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageConnectivity: (suspend (ImageModelConfig) -> Result<String>)? = null,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null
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
    onProbeImageConnectivity: (suspend (ImageModelConfig) -> Result<String>)? = null
) {
    var imgProvider by remember(imageConfig) { mutableStateOf(imageConfig.providerType) }
    var imgBaseUrl by remember(imageConfig) { mutableStateOf(imageConfig.baseUrl) }
    var imgModel by remember(imageConfig) { mutableStateOf(imageConfig.modelName) }
    val credential = remember(imageConfig) { ConnectionCredential(imageConfig.baseUrl, imageConfig.apiKey, imageConfig.providerType) }
    var imgSize by remember(imageConfig) { mutableStateOf(imageConfig.size.ifBlank { "720x1280" }) }
    val draft = imageConfig.copy(providerType = imgProvider, baseUrl = imgBaseUrl.trim(), modelName = imgModel.trim(),
        apiKey = credential.forConnection(imgBaseUrl, imgProvider).trim(), size = imgSize.trim().ifBlank { "720x1280" })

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
                            credential.moveTo(p.defaultBaseUrl, p)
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
                value = credential.forConnection(imgBaseUrl, imgProvider),
                onValueChange = { credential.edit(imgBaseUrl, it, imgProvider) },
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
                    onValueChange = { credential.moveTo(it, imgProvider); imgBaseUrl = it },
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
                if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && !isValidHttpUrl(trimmedUrl)) {
                    onNotice("文生图 Base URL 必须以 http:// 或 https:// 开头")
                } else if (imgProvider != ImageProviderType.LOCAL_KEYFRAME && trimmedModel.isBlank()) {
                    onNotice("文生图 Model ID 不能为空")
                } else {
                    onSaveImage(draft)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("生图", draft, onProbeImageConnectivity)
    }
}

@Composable
internal fun ImageHostConfigCard(
    imageHostConfig: ImageHostConfig,
    onSaveImageHost: (ImageHostConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeImageHostConnectivity: (suspend (ImageHostConfig) -> Result<String>)? = null
) {
    var hostMode by remember(imageHostConfig) { mutableStateOf(imageHostConfig.mode) }
    var hostUploadUrl by remember(imageHostConfig) { mutableStateOf(imageHostConfig.uploadUrl) }
    val credential = remember(imageHostConfig) { ConnectionCredential(imageHostConfig.uploadUrl, imageHostConfig.apiKey, imageHostConfig.mode) }
    var hostPublicUrlOverride by remember(imageHostConfig) { mutableStateOf(imageHostConfig.publicUrlOverride) }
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
                    text = "免 Key 开箱即用：自动上传本地首尾帧/参考图与干声至免费临时图床（24小时有效），无需填写 URL 或 API Key，直接点击下方保存即可启用。",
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
                        if (trimmedHostUrl.isNotBlank() && !isValidHttpUrl(trimmedHostUrl)) {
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
