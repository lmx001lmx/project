package com.huangguo.drama.ui.models

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.ui.theme.HuangguoColors

// ==================== Panel 2: Audio Host Config ====================

@Composable
fun Wave8AudioHostConfigCard(
    config: AudioHostConfig,
    onSaveAudioHostConfig: (AudioHostConfig) -> Unit,
    modifier: Modifier = Modifier,
    statusMessage: String? = null
) {
    var enabled by remember(config) { mutableStateOf(config.enabled) }
    var uploadUrl by remember(config) { mutableStateOf(config.uploadUrl) }
    val credential = remember(config) { ConnectionCredential(config.uploadUrl, config.apiKey) }
    var authHeaderName by remember(config) { mutableStateOf(config.authHeaderName) }
    var authValuePrefix by remember(config) { mutableStateOf(config.authValuePrefix) }
    var formFieldName by remember(config) { mutableStateOf(config.formFieldName) }
    var responseUrlJsonPath by remember(config) { mutableStateOf(config.responseUrlJsonPath) }
    var publicUrlOverride by remember(config) { mutableStateOf(config.publicUrlOverride) }
    var showAdvanced by remember { mutableStateOf(false) }
    var revealKey by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }

    val isReady = enabled && uploadUrl.isNotBlank()

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "公网音频托管 (LipSync)",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Wave8Badge(
                        text = if (isReady) "已就绪" else if (enabled) "待配置" else "未启用",
                        background = if (isReady) HuangguoColors.SuccessSoftBg else HuangguoColors.SurfaceElevated,
                        contentColor = if (isReady) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted
                    )
                }
                Text(
                    text = "上传本地配音 WAV/MP3 获取公网直链，供云端对口型引擎拉取",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    validationError = null
                },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Wave8AccentBlue
                )
            )
        }

        OutlinedTextField(
            value = uploadUrl,
            onValueChange = {
                credential.moveTo(it)
                uploadUrl = it
                validationError = null
            },
            label = { Text("上传接口 URL") },
            placeholder = { Text("https://upload.example.com/v1/audio") },
            singleLine = true,
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = credential.forConnection(uploadUrl),
            onValueChange = { credential.edit(uploadUrl, it) },
            label = { Text("API Key / Token (可选)") },
            singleLine = true,
            visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { revealKey = !revealKey }) {
                    Text(
                        text = if (revealKey) "隐藏" else "显示",
                        color = Wave8AccentBlue,
                        fontSize = 11.sp
                    )
                }
            },
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        OutlinedTextField(
            value = responseUrlJsonPath,
            onValueChange = { responseUrlJsonPath = it },
            label = { Text("响应直链 JSON 路径") },
            placeholder = { Text("data.url") },
            singleLine = true,
            colors = wave8FieldColors(),
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = if (showAdvanced) "收起高级鉴权与表单字段 ▲" else "展开高级鉴权与表单字段 ▼",
            color = Wave8AccentBlue,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .clickable { showAdvanced = !showAdvanced }
                .padding(vertical = 2.dp)
        )

        if (showAdvanced) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = authHeaderName,
                    onValueChange = { authHeaderName = it },
                    label = { Text("鉴权 Header") },
                    singleLine = true,
                    colors = wave8FieldColors(),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = authValuePrefix,
                    onValueChange = { authValuePrefix = it },
                    label = { Text("值前缀") },
                    singleLine = true,
                    colors = wave8FieldColors(),
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = formFieldName,
                onValueChange = { formFieldName = it },
                label = { Text("表单文件字段名") },
                placeholder = { Text("file") },
                singleLine = true,
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = publicUrlOverride,
                onValueChange = { publicUrlOverride = it },
                label = { Text("公网域名/直链覆盖 (可选)") },
                placeholder = { Text("https://cdn.example.com/") },
                singleLine = true,
                colors = wave8FieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (!validationError.isNullOrBlank()) {
            Text(
                text = validationError.orEmpty(),
                color = HuangguoColors.ErrorInk,
                fontSize = 11.5.sp
            )
        }

        Button(
            onClick = {
                val trimmedUrl = uploadUrl.trim()
                if (enabled && trimmedUrl.isEmpty()) {
                    validationError = "启用音频托管时请填写上传接口 URL"
                } else {
                    validationError = null
                    onSaveAudioHostConfig(
                        AudioHostConfig(
                            enabled = enabled,
                            uploadUrl = trimmedUrl,
                            apiKey = credential.forConnection(trimmedUrl).trim(),
                            authHeaderName = authHeaderName.trim().ifEmpty { "Authorization" },
                            authValuePrefix = authValuePrefix,
                            formFieldName = formFieldName.trim().ifEmpty { "file" },
                            responseUrlJsonPath = responseUrlJsonPath.trim().ifEmpty { "data.url" },
                            publicUrlOverride = publicUrlOverride.trim()
                        )
                    )
                }
            },
            shape = Wave8ControlShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Wave8AccentBlue,
                contentColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "保存音频托管配置",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (!statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(message = statusMessage, isError = false)
        }
    }
}
