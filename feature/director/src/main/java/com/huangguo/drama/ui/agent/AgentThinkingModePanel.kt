package com.huangguo.drama.ui.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentThinkingEffort
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ThinkingModeControlPanel(
    enabled: Boolean,
    effort: AgentThinkingEffort,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectEffort: (AgentThinkingEffort) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(
                1.dp,
                if (enabled) HuangguoColors.MangoGold.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "思考模式（Thinking）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (enabled) {
                        Text(
                            text = effort.shortLabel,
                            color = HuangguoColors.MangoGold,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(HuangguoColors.InfoSoftBg)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    text = if (enabled) effort.subtitle else "开启后可按 Low / Medium / High / XHigh / Max 调节总脑推理深度",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = HuangguoColors.MangoGold,
                    uncheckedThumbColor = HuangguoColors.SurfaceCard,
                    uncheckedTrackColor = HuangguoColors.BorderSubtle,
                    uncheckedBorderColor = HuangguoColors.TextMuted
                )
            )
        }

        AnimatedVisibility(visible = enabled) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AgentThinkingEffort.entries.forEach { level ->
                    val selected = effort == level
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard
                            )
                            .border(
                                1.dp,
                                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(9.dp)
                            )
                            .clickable { onSelectEffort(level) }
                            .padding(vertical = 7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = level.shortLabel,
                            color = if (selected) Color.White else HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}
