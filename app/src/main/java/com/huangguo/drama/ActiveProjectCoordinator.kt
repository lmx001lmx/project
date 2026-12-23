package com.huangguo.drama

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentSessionState
import com.huangguo.drama.agent.ApprovalKind
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 统一的活跃项目判定：
 * - 导演空闲时，进入工作台/书架可自动把导演会话切到当前作品；
 * - 导演正在执行、排队或等待审批时，不抢占会话，只提示当前运行中的作品。
 */
internal fun AgentSessionState.hasBlockingWork(
    queuedMessageCount: Int,
    externalWorkBusy: Boolean = false
): Boolean {
    val blockingApproval = pendingApproval?.let { it.kind != ApprovalKind.BUDGET_LIMIT } == true
    return isRunning || queuedMessageCount > 0 || externalWorkBusy || blockingApproval
}

internal fun AgentSessionState.isBusyOnOtherProject(
    projectId: String,
    queuedMessageCount: Int,
    externalWorkBusy: Boolean = false
): Boolean {
    val clean = projectId.trim()
    return clean.isNotEmpty() &&
        this.projectId.isNotBlank() &&
        this.projectId != clean &&
        hasBlockingWork(queuedMessageCount, externalWorkBusy)
}

/**
 * 导演仍在处理另一部作品时，在工作台顶部展示非阻塞提示，
 * 用户可以选择返回导演查看，或暂停当前任务并切换到本作品。
 */
@Composable
internal fun ActiveProjectBusyBanner(
    activeProjectTitle: String,
    studioProjectTitle: String,
    statusText: String,
    switching: Boolean,
    onReturnToDirector: () -> Unit,
    onPauseAndSwitch: () -> Unit
) {
    val activeName = activeProjectTitle.trim().ifBlank { "另一部作品" }
    val studioName = studioProjectTitle.trim().ifBlank { "当前作品" }
    val progress = statusText.trim().ifBlank { "任务执行中" }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.AccentSoftBg)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Text(
            text = "AI 导演仍在处理《$activeName》",
            color = HuangguoColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "当前进度：$progress。你正在浏览《$studioName》，会话暂未切换。",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "返回导演",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !switching, onClick = onReturnToDirector)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = if (switching) "正在切换…" else "暂停并切换",
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !switching, onClick = onPauseAndSwitch)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }
    }
}
