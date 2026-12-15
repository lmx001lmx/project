package com.huangguo.drama.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ProviderEditDialog(
    config: VideoModelConfig,
    onDismiss: () -> Unit,
    onSave: suspend (VideoModelConfig) -> Unit
) {
    val providerKey = config
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var baseUrl by remember(providerKey) { mutableStateOf(config.baseUrl) }
    var modelName by remember(providerKey) { mutableStateOf(config.modelName) }
    val credential = remember(providerKey) { ConnectionCredential(config.baseUrl, config.apiKey) }
    val secondary = remember(providerKey) { ConnectionCredential(config.baseUrl, config.secondaryKey) }
    var resolution by remember(providerKey) { mutableStateOf(config.defaultResolution) }
    var showSecret by remember(providerKey) { mutableStateOf(false) }
    var validationError by remember(providerKey) { mutableStateOf<String?>(null) }

    var submitPath by remember(providerKey) { mutableStateOf(config.customTemplate.submitPath) }
    var pollPath by remember(providerKey) { mutableStateOf(config.customTemplate.pollPathTemplate) }
    var bodyTemplate by remember(providerKey) { mutableStateOf(config.customTemplate.requestBodyTemplate) }
    var taskIdPath by remember(providerKey) { mutableStateOf(config.customTemplate.taskIdPath) }
    var statusPath by remember(providerKey) { mutableStateOf(config.customTemplate.statusPath) }
    var videoUrlPath by remember(providerKey) { mutableStateOf(config.customTemplate.videoUrlPath) }

    BackHandler { if (!saving) onDismiss() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xB8000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { if (!saving) onDismiss() }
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
                        onValueChange = {
                            credential.moveTo(it)
                            secondary.moveTo(it)
                            if (it.trim() != baseUrl.trim()) {
                                bodyTemplate = com.huangguo.drama.domain.model.CustomApiTemplate().requestBodyTemplate
                                showSecret = false
                            }
                            baseUrl = it
                        },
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
                            value = credential.forConnection(baseUrl),
                            onValueChange = { credential.edit(baseUrl, it) },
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
                                value = secondary.forConnection(baseUrl),
                                onValueChange = { secondary.edit(baseUrl, it) },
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
                    TextButton(enabled = !saving, onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
                    TextButton(enabled = !saving, onClick = {
                        if (saving) return@TextButton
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
                                val template = if (trimmedUrl == config.baseUrl.trim()) config.customTemplate
                                    else com.huangguo.drama.domain.model.CustomApiTemplate()
                                val draft = config.copy(
                                        baseUrl = trimmedUrl,
                                        modelName = trimmedModel,
                                        apiKey = credential.forConnection(trimmedUrl).trim(),
                                        secondaryKey = secondary.forConnection(trimmedUrl).trim(),
                                        defaultResolution = resolution,
                                        customTemplate = template.copy(
                                            submitPath = submitPath.trim(),
                                            pollPathTemplate = pollPath.trim(),
                                            requestBodyTemplate = bodyTemplate,
                                            taskIdPath = taskIdPath.trim(),
                                            statusPath = statusPath.trim(),
                                            videoUrlPath = videoUrlPath.trim()
                                        )
                                    )
                                saving = true
                                scope.launch {
                                    try {
                                        onSave(draft)
                                    } catch (ce: CancellationException) {
                                        throw ce
                                    } catch (_: Exception) {
                                        validationError = "配置保存失败，请检查存储后重试"
                                    } finally {
                                        saving = false
                                    }
                                }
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
