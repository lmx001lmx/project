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
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun LipSyncProviderConfigCard(
    lipSyncConfig: LipSyncModelConfig,
    onSaveLipSync: (LipSyncModelConfig) -> Unit,
    onNotice: (String) -> Unit,
    onProbeLipSyncConnectivity: (suspend (LipSyncModelConfig) -> Result<String>)? = null
) {
    var lipProvider by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.providerType) }
    var lipBaseUrl by remember(lipSyncConfig) { mutableStateOf(lipSyncConfig.baseUrl) }
    val credential = remember(lipSyncConfig) { ConnectionCredential(lipSyncConfig.baseUrl, lipSyncConfig.apiKey, lipSyncConfig.providerType) }
    val secondary = remember(lipSyncConfig) { ConnectionCredential(lipSyncConfig.baseUrl, lipSyncConfig.secondaryKey, lipSyncConfig.providerType) }
    val draft = lipSyncConfig.copy(providerType = lipProvider, baseUrl = lipBaseUrl.trim(),
        apiKey = credential.forConnection(lipBaseUrl, lipProvider).trim(), secondaryKey = secondary.forConnection(lipBaseUrl, lipProvider))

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
                            credential.moveTo(p.defaultBaseUrl, p)
                            secondary.moveTo(p.defaultBaseUrl, p)
                            lipProvider = p
                            lipBaseUrl = p.defaultBaseUrl
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (lipProvider != LipSyncProviderType.DISABLED) {
            OutlinedTextField(
                value = credential.forConnection(lipBaseUrl, lipProvider),
                onValueChange = { credential.edit(lipBaseUrl, it, lipProvider) },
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
                    onValueChange = {
                        credential.moveTo(it, lipProvider)
                        secondary.moveTo(it, lipProvider)
                        lipBaseUrl = it
                    },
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
                    onSaveLipSync(draft)
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        DraftProbe("口型", draft, onProbeLipSyncConnectivity)
    }
}
