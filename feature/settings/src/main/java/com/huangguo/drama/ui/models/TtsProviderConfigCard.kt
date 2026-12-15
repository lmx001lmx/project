package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun TtsProviderConfigCard(
    ttsConfig: TtsModelConfig,
    onSaveTts: (TtsModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeTtsConnectivity: (suspend (TtsModelConfig) -> Result<String>)? = null
) {
    var ttsProvider by remember(ttsConfig) { mutableStateOf(ttsConfig.providerType) }
    var ttsBaseUrl by remember(ttsConfig) { mutableStateOf(ttsConfig.baseUrl) }
    var ttsModel by remember(ttsConfig) { mutableStateOf(ttsConfig.modelName) }
    val credential = remember(ttsConfig) { ConnectionCredential(ttsConfig.baseUrl, ttsConfig.apiKey, ttsConfig.providerType) }
    var ttsVoice by remember(ttsConfig) { mutableStateOf(ttsConfig.defaultVoiceId) }
    val draft = ttsConfig.copy(providerType = ttsProvider, baseUrl = ttsBaseUrl.trim(), modelName = ttsModel.trim(),
        apiKey = credential.forConnection(ttsBaseUrl, ttsProvider).trim(), defaultVoiceId = ttsVoice.trim())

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
                            credential.moveTo(p.defaultBaseUrl, p)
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
                value = credential.forConnection(ttsBaseUrl, ttsProvider),
                onValueChange = { credential.edit(ttsBaseUrl, it, ttsProvider) },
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
                    onValueChange = { credential.moveTo(it, ttsProvider); ttsBaseUrl = it },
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
                    onSaveTts(draft)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("配音", draft, onProbeTtsConnectivity)
    }
}
