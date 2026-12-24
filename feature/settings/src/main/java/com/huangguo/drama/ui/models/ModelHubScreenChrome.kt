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
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ModelHubHeader(
    onBack: (() -> Unit)?,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    activeDefaultProviderId: String,
    imageConfig: ImageModelConfig,
    imageHostConfig: ImageHostConfig,
    llmConfig: LlmModelConfig,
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
                text = "诊断、图床与备份",
                color = HuangguoColors.TextPrimary,
                fontSize = 21.sp,
                fontWeight = FontWeight.ExtraBold
            )
        }
        Text(
            text = "全链路体检 · 图床配置 · 费用日志 · AES-256-GCM 加密备份",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp
        )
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
    val tabs = listOf("漫改体检 & 治理", "图床配置", "费用 & 日志")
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
