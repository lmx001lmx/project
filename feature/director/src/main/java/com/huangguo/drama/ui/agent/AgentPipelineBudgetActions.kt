package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.agent.safeCny
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun BudgetCostCard(
    spentCny: Double,
    policy: AgentApprovalPolicy
) {
    // The session doesn't include other sessions' charges or outstanding project reservations.
    // Never calculate project utilization from the session subtotal.

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "费用统计",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.TextPrimary
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SandContainer)
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = policy.budgetApprovalLabel(),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextSecondary
                    )
                }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = String.format(Locale.US, "¥%.2f", spentCny.safeCny()),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = HuangguoColors.TextPrimary
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "本会话累计估算费用",
                    fontSize = 12.sp,
                    color = HuangguoColors.TextMuted,
                    modifier = Modifier.padding(bottom = 2.dp)
                )
            }
            Text(
                text = "本会话的估算不包含其他会话和未结算请求，实际费用以服务商账单为准。",
                fontSize = 11.5.sp,
                color = HuangguoColors.TextMuted
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuickActionsSection(
    isRunning: Boolean,
    onTriggerQualityCheck: (() -> Unit)?,
    onPauseRun: () -> Unit,
    onOpenBible: () -> Unit,
    onOpenQueue: (() -> Unit)?,
    onOpenProjectStudio: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "快捷行动",
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = HuangguoColors.TextMuted
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onTriggerQualityCheck != null) {
                WarmCapsuleActionButton(
                    label = if (isRunning) "运行中，暂不可质检" else "一键质检当前进度",
                    enabled = !isRunning,
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    borderColor = HuangguoColors.MangoGold,
                    onClick = {
                        onDismiss()
                        onTriggerQualityCheck()
                    }
                )
            }
            if (isRunning) {
                WarmCapsuleActionButton(
                    label = "暂停运行",
                    containerColor = HuangguoColors.ErrorSoftBg,
                    contentColor = HuangguoColors.ErrorInk,
                    borderColor = HuangguoColors.CrimsonHot.copy(alpha = 0.4f),
                    onClick = onPauseRun
                )
            }
            WarmCapsuleActionButton(
                label = "打开设定集",
                containerColor = HuangguoColors.SandContainer,
                contentColor = HuangguoColors.TextPrimary,
                borderColor = HuangguoColors.BorderSubtle,
                onClick = {
                    onDismiss()
                    onOpenBible()
                }
            )
            if (onOpenQueue != null) {
                WarmCapsuleActionButton(
                    label = "进入生成队列",
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary,
                    borderColor = HuangguoColors.BorderSubtle,
                    onClick = {
                        onDismiss()
                        onOpenQueue()
                    }
                )
            }
            if (onOpenProjectStudio != null) {
                WarmCapsuleActionButton(
                    label = "专业工作台",
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextSecondary,
                    borderColor = HuangguoColors.BorderSubtle,
                    onClick = {
                        onDismiss()
                        onOpenProjectStudio()
                    }
                )
            }
        }
    }
}

@Composable
private fun WarmCapsuleActionButton(
    label: String,
    containerColor: Color,
    contentColor: Color,
    borderColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(containerColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            maxLines = 1
        )
    }
}
