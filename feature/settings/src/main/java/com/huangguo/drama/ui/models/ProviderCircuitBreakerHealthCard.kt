package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ProviderCircuitBreakerHealthCard(
    providerHealthStatuses: List<ProviderHealthStatus>,
    onResetProviderCircuit: (providerId: String?) -> Unit,
    onNotice: (String) -> Unit
) {
    val hasUnhealthy = providerHealthStatuses.any { it.state != CircuitState.CLOSED }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "视频引擎健康与熔断状态",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "连续失败自动熔断冷却，避免无效重试消耗配额",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            if (hasUnhealthy) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "全部重置",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .clickable {
                            onResetProviderCircuit(null)
                            onNotice("已重置全部视频引擎熔断状态")
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        if (providerHealthStatuses.isEmpty()) {
            Text(
                text = "全部视频引擎运行健康，暂无熔断记录",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            providerHealthStatuses.forEach { status ->
                val providerLabel = VideoProviderType.entries
                    .firstOrNull { it.id == status.providerId }?.displayName
                    ?: status.providerId
                val (badgeBg, badgeColor) = when (status.state) {
                    CircuitState.CLOSED -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
                    CircuitState.HALF_OPEN -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
                    CircuitState.OPEN -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
                }
                val cooldownSec = ((status.remainingCooldownMs.coerceAtLeast(0L) + 999L) / 1000L)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = providerLabel,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Text(
                                text = status.state.label,
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(badgeBg)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (status.consecutiveFailures > 0 || cooldownSec > 0L) {
                            val cooldownPart = if (cooldownSec > 0L) " · 剩余冷却 ${cooldownSec}s" else ""
                            Text(
                                text = "连续失败 ${status.consecutiveFailures} 次$cooldownPart",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 10.5.sp
                            )
                        }
                        if (status.lastError.isNotBlank() && status.state != CircuitState.CLOSED) {
                            Text(
                                text = status.lastError,
                                color = HuangguoColors.ErrorInk,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (status.state != CircuitState.CLOSED) {
                        Text(
                            text = "重置",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .clickable {
                                    onResetProviderCircuit(status.providerId)
                                    onNotice("已重置「$providerLabel」熔断状态")
                                }
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }
}
