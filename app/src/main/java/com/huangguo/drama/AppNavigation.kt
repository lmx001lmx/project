package com.huangguo.drama

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors

internal enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    DIRECTOR("agent_director", "AI 导演", HuangguoIcons.AutoAwesome),
    WORKBENCH("workbench", "书架", HuangguoIcons.Bookmark),
    QUEUE("queue", "任务队列", HuangguoIcons.CloudQueue),
    MODELS("models", "模型与设置", HuangguoIcons.Tune)
}

/**
 * 顶层导航统一为「书架 / 任务队列 / 模型与设置」。
 * AI 导演作为项目工作区能力保留 `agent_director` 路由，从书架与项目工作区进入，
 * 不再占用底部导航槽位。
 */
internal fun mainTabs(@Suppress("UNUSED_PARAMETER") agentEnabled: Boolean): List<TopTab> =
    listOf(TopTab.WORKBENCH, TopTab.QUEUE, TopTab.MODELS)

internal const val ROUTE_ROLES = "model_roles"
internal const val ROUTE_ENGINES = "workbench_engines"


internal fun buildStudioRoute(projectId: String): String =
    "studio/${Uri.encode(projectId.trim())}"

@Composable
internal fun HuangguoBottomBar(
    tabs: List<TopTab>,
    currentRoute: String?,
    runningQueueCount: Int = 0,
    onSelectTab: (TopTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFAFFFFFF))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(HuangguoColors.BorderSubtle)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .selectableGroup()
                .padding(vertical = 4.dp, horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { tab ->
                val selected = currentRoute == tab.route
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .selectable(selected = selected, role = Role.Tab) { onSelectTab(tab) }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = if (selected) {
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 14.dp, vertical = 4.dp)
                        } else {
                            Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        }
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = if (tab == TopTab.QUEUE && runningQueueCount > 0) "$runningQueueCount 个后台任务" else null,
                            tint = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            modifier = Modifier.size(21.dp)
                        )
                        if (tab == TopTab.QUEUE && runningQueueCount > 0) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .size(7.dp)
                                    .clip(RoundedCornerShape(99.dp))
                                    .background(HuangguoColors.MangoGold)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = tab.label,
                        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
internal fun BoxScope.AppNotice(message: String?, accent: Color, onDismiss: () -> Unit) {
    if (message.isNullOrBlank()) return
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = message,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "关闭",
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clickable(onClick = onDismiss)
                .padding(start = 10.dp)
        )
    }
}
