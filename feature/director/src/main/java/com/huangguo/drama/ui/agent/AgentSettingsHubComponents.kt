package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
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
import com.huangguo.drama.agent.AgentApprovalPolicy
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun WarmPaperSettingRow(
    title: String,
    subtitle: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = HuangguoColors.TextMuted,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 12.5.sp,
            lineHeight = 18.sp
        )
        if (value.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Text(
                    text = value,
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
internal fun ApprovalQuickSelectDialog(
    currentPolicy: AgentApprovalPolicy,
    onDismiss: () -> Unit,
    onSelect: (AgentApprovalPolicy) -> Unit
) {
    val options = listOf(
        Triple(
            "关键节点手动审批（推荐）",
            "定妆照确认，及项目累计已用+本次预估超出上限时弹窗审批；硬熔断上限仍在费用管控独立生效",
            currentPolicy.copy(
                pauseAfterCharacterPortraits = true,
                pauseOnBudgetLimit = true,
                pauseAfterChapterStoryboard = false
            )
        ),
        Triple(
            "半自动（按项目累计预算拦截）",
            "自动推进角色与分集，仅在项目累计已用+本次预估超上限时暂停确认；硬熔断仍在费用管控独立生效",
            currentPolicy.copy(
                pauseAfterCharacterPortraits = false,
                pauseOnBudgetLimit = true,
                pauseAfterChapterStoryboard = false
            )
        ),
        Triple(
            "全自动放行（跳过智能体确认）",
            "跳过智能体弹窗确认直接推进（提示：费用管控中的项目与月度硬熔断仍会独立拦截）",
            currentPolicy.copy(
                pauseAfterCharacterPortraits = false,
                pauseOnBudgetLimit = false,
                pauseAfterChapterStoryboard = false
            )
        )
    )

    StudioBottomSheet(onDismiss = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("审批模式", color = HuangguoColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            options.forEach { (label, desc, candidate) ->
                val isSelected = candidate.pauseAfterCharacterPortraits == currentPolicy.pauseAfterCharacterPortraits &&
                    candidate.pauseOnBudgetLimit == currentPolicy.pauseOnBudgetLimit &&
                    candidate.pauseAfterChapterStoryboard == currentPolicy.pauseAfterChapterStoryboard
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isSelected) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                        .border(
                            width = 1.dp,
                            color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            shape = RoundedCornerShape(12.dp)
                        )
                        .clickable { onSelect(candidate) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = label,
                        color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = desc,
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("关闭") }
        }
    }
}
