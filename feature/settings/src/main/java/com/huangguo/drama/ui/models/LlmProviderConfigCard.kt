package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun LlmProviderConfigCard(
    draftMemory: ModelHubDraftMemory,
    llmConfig: LlmModelConfig,
    onSaveLlm: (LlmModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeLlmConnectivity: (suspend (LlmModelConfig) -> Result<String>)? = null
) {
    var baseUrl by draftMemory.state("llm.baseUrl", llmConfig) { llmConfig.baseUrl }
    var modelName by draftMemory.state("llm.modelName", llmConfig) { llmConfig.modelName }
    val credential = draftMemory.state("llm.credential", llmConfig) {
        ConnectionCredential(llmConfig.baseUrl, llmConfig.apiKey)
    }.value
    val apiKey = credential.forConnection(baseUrl)
    val draft = llmConfig.copy(baseUrl = baseUrl.trim(), modelName = modelName.trim(), apiKey = apiKey.trim())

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
            Text("编剧大模型（OpenAI / Anthropic / Gemini 协议）", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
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
            onValueChange = { credential.edit(baseUrl, it) },
            label = { Text("API Key（未填则使用本地模板引擎）") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            colors = hubFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        AdvancedConnectionParamsSection(
            summaryHint = "Base URL（按域名自动识别 OpenAI / Anthropic / Gemini 协议）：$baseUrl"
        ) {
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { credential.moveTo(it); baseUrl = it },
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
                    onSaveLlm(draft)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("编剧", draft, onProbeLlmConnectivity)
    }
}
