package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

// ==================== Panel 3: Cost Governance & Circuit Breakers ====================

@Composable
fun Wave8CostGovernanceAndBreakerCard(
    costConfig: CostGovernanceConfig,
    providerStatuses: List<ProviderHealthStatus>,
    onSaveCostGovernanceConfig: (CostGovernanceConfig) -> Unit,
    onResetCircuitBreaker: (String) -> Unit,
    modifier: Modifier = Modifier,
    onResetAllCircuitBreakers: (() -> Unit)? = null,
    statusMessage: String? = null
) {
    val openCount = providerStatuses.count { it.state == CircuitState.OPEN }
    val halfOpenCount = providerStatuses.count { it.state == CircuitState.HALF_OPEN }
    val closedCount = providerStatuses.count { it.state == CircuitState.CLOSED }
    val hasTrippedBreaker = openCount > 0 || halfOpenCount > 0 ||
        providerStatuses.any { it.consecutiveFailures > 0 }

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "供应商熔断器状态",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "健康 $closedCount · 半开 $halfOpenCount · 熔断 $openCount",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            if (onResetAllCircuitBreakers != null && hasTrippedBreaker) {
                TextButton(onClick = onResetAllCircuitBreakers) {
                    Text(
                        text = "全部重置",
                        color = Wave8AccentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (providerStatuses.isEmpty()) {
            Text(
                text = "暂无供应商熔断记录，所有引擎当前处于健康可用状态。",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                providerStatuses.forEach { status ->
                    Wave8CircuitBreakerRow(
                        status = status,
                        onReset = { onResetCircuitBreaker(status.providerId) }
                    )
                }
            }
        }

        if (!statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(message = statusMessage, isError = false)
        }
    }
}

@Composable
private fun Wave8CircuitBreakerRow(
    status: ProviderHealthStatus,
    onReset: () -> Unit
) {
    val (badgeBg, badgeFg) = when (status.state) {
        CircuitState.CLOSED -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
        CircuitState.HALF_OPEN -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
        CircuitState.OPEN -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
    }
    val canReset = status.state != CircuitState.CLOSED || status.consecutiveFailures > 0

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Wave8ControlShape)
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, Wave8CardBorder, Wave8ControlShape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = status.providerId,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Wave8Badge(
                    text = status.state.label,
                    background = badgeBg,
                    contentColor = badgeFg
                )
            }
            if (canReset) {
                Text(
                    text = "重置熔断",
                    color = Wave8AccentBlue,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .border(1.dp, Wave8AccentBlue.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .clickable(onClick = onReset)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        val detailParts = buildList {
            add("连续失败 ${status.consecutiveFailures} 次")
            if (status.remainingCooldownMs > 0L) {
                add("剩余冷却 ${formatCooldownDuration(status.remainingCooldownMs)}")
            }
        }
        Text(
            text = detailParts.joinToString(" · "),
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )

        if (status.lastError.isNotBlank()) {
            Text(
                text = "最近异常：${status.lastError}",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
