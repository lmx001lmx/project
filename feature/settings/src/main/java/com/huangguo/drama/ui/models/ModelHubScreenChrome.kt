package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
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
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ModelHubHeader(
    onBack: (() -> Unit)?,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    videoConfigs: List<VideoModelConfig>,
    activeDefaultProviderId: String,
    imageConfig: ImageModelConfig,
    imageHostConfig: ImageHostConfig,
    llmConfig: LlmModelConfig,
    ttsConfig: TtsModelConfig,
    lipSyncConfig: LipSyncModelConfig
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) TextButton(onClick = onBack) { Text("返回") }
            Text(
                text = if (onBack == null) "AI 模型引擎中心" else "工作台引擎与诊断",
                color = HuangguoColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Text(
            text = "全链路体检 · 视频/生图/图床/TTS/口型/编剧 · AES-256-GCM 加密",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp
        )
        Spacer(modifier = Modifier.height(10.dp))
        val activeVideoCfg = videoConfigs.firstOrNull { it.providerType.id == activeDefaultProviderId }
            ?: videoConfigs.firstOrNull()
        val readinessItems = listOf(
            Triple("视频", activeVideoCfg != null && (activeVideoCfg.providerType == VideoProviderType.LOCAL_DEMO || activeVideoCfg.apiKey.isNotBlank()), 0),
            Triple("生图", imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME || imageConfig.apiKey.isNotBlank(), 1),
            Triple("图床", imageHostConfig.mode == ImageHostMode.LITTERBOX_FREE || imageHostConfig.uploadUrl.isNotBlank(), 1),
            Triple("编剧", llmConfig.apiKey.isNotBlank(), 2),
            Triple("配音", ttsConfig.providerType == TtsProviderType.LOCAL_SYNTH_TTS || ttsConfig.apiKey.isNotBlank(), 2),
            Triple("口型", lipSyncConfig.providerType != LipSyncProviderType.DISABLED && lipSyncConfig.apiKey.isNotBlank(), 2)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            readinessItems.forEach { (label, ready, targetTab) ->
                val dotColor = if (ready) HuangguoColors.EmeraldDone else HuangguoColors.FlameOrange
                val pillBg = if (selectedTab == targetTab) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard
                val pillBorder = if (selectedTab == targetTab) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(99.dp))
                        .background(pillBg)
                        .border(1.dp, pillBorder, RoundedCornerShape(99.dp))
                        .clickable { onSelectTab(targetTab) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(dotColor)
                    )
                    Text(
                        text = label,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
internal fun ModelHubNoticeBar(
    message: String,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(HuangguoColors.AccentSoftBg)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(message, color = HuangguoColors.MangoGold, fontSize = 12.sp, modifier = Modifier.weight(1f))
        TextButton(
            onClick = onDismiss,
            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
        ) {
            Text("关闭", color = HuangguoColors.TextMuted, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun ModelHubTabRow(
    selectedTab: Int,
    onSelectTab: (Int) -> Unit
) {
    val tabs = listOf("视频 & 体检", "生图 & 图床", "编剧/语音 & 日志")
    TabRow(
        selectedTabIndex = selectedTab,
        containerColor = HuangguoColors.SurfaceDark,
        contentColor = HuangguoColors.MangoGold,
        indicator = { positions ->
            if (selectedTab < positions.size) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                    color = HuangguoColors.MangoGold
                )
            }
        }
    ) {
        tabs.forEachIndexed { idx, label ->
            Tab(
                selected = selectedTab == idx,
                onClick = { onSelectTab(idx) },
                text = {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedTab == idx) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            )
        }
    }
}
