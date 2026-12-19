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
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
fun Wave8CircuitBreakerCard(
    providerStatuses: List<ProviderHealthStatus>,
    onResetCircuitBreaker: (String) -> Unit,
    modifier: Modifier = Modifier,
    onResetAllCircuitBreakers: (() -> Unit)? = null,
    statusMessage: String? = null
) {
    val failedCount = providerStatuses.count { it.consecutiveFailures > 0 || it.lastError.isNotBlank() }
    val healthyCount = providerStatuses.size - failedCount
    val hasFailureRecords = failedCount > 0

    Wave8StudioCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "模型服务请求记录",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "正常记录 $healthyCount · 最近失败 $failedCount",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            if (onResetAllCircuitBreakers != null && hasFailureRecords) {
                TextButton(onClick = onResetAllCircuitBreakers) {
                    Text(
                        text = "清空记录",
                        color = Wave8AccentBlue,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        if (providerStatuses.isEmpty()) {
            Text(
                text = "暂无服务请求记录，可以直接发起请求。",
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
    val hasFailures = status.consecutiveFailures > 0 || status.lastError.isNotBlank()
    val (badgeBg, badgeFg) = if (hasFailures) {
        HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
    } else {
        HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
    }
    val canReset = hasFailures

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
                    text = if (hasFailures) "最近失败" else "正常记录",
                    background = badgeBg,
                    contentColor = badgeFg
                )
            }
            if (canReset) {
                Text(
                    text = "清除记录",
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

        Text(
            text = "连续失败 ${status.consecutiveFailures} 次 · 可直接重试",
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
