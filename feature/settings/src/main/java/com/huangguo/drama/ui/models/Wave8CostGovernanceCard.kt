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
    val safeInitial = remember(costConfig) { costConfig.sanitized() }
    var monthlyInput by remember(safeInitial) {
        mutableStateOf(formatBudgetInputValue(safeInitial.monthlyBudgetCapCny))
    }
    var projectInput by remember(safeInitial) {
        mutableStateOf(formatBudgetInputValue(safeInitial.projectBudgetCapCny))
    }
    var warningPercentInput by remember(safeInitial) {
        mutableStateOf(safeInitial.warningThresholdPercent.toString())
    }
    var hardStopEnabled by remember(safeInitial) {
        mutableStateOf(safeInitial.hardStopEnabled)
    }
    var validationError by remember { mutableStateOf<String?>(null) }

    val parsedMonthly = parseBudgetInput(monthlyInput)
    val hasCap = (parsedMonthly ?: 0.0) > 0 || (parseBudgetInput(projectInput) ?: 0.0) > 0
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
                    text = "成本治理与熔断保护",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "配置月度/项目预算上限、超限硬拦截及供应商熔断状态",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp
                )
            }
            Wave8Badge(
                text = if (!hasCap) "未设上限" else if (hardStopEnabled) "硬拦截开启" else "仅预警",
                background = if (hardStopEnabled) HuangguoColors.WarningSoftBg else HuangguoColors.SurfaceElevated,
                contentColor = if (hardStopEnabled) HuangguoColors.WarningInk else HuangguoColors.TextSecondary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = monthlyInput,
                onValueChange = {
                    monthlyInput = it
                    validationError = null
                },
                label = { Text("月度上限 (¥)") },
                placeholder = { Text("0 为不限") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = projectInput,
                onValueChange = {
                    projectInput = it
                    validationError = null
                },
                label = { Text("项目上限 (¥)") },
                placeholder = { Text("0 为不限") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
        }

        Text("小数用点，逗号仅作三位分组。留空或 0 表示不限额。", color = HuangguoColors.TextMuted, fontSize = 11.sp)
        if (parsedMonthly != null && parsedMonthly > 0.0) {
            val dailyReference = parsedMonthly / 30.0
            Text(
                text = String.format(Locale.US, "按月度上限折算日均参考：约 ¥%.2f / 天", dailyReference),
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = warningPercentInput,
                onValueChange = {
                    warningPercentInput = it.filter { ch -> ch.isDigit() }.take(3)
                    validationError = null
                },
                label = { Text("预警阈值 (%)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = wave8FieldColors(),
                modifier = Modifier.weight(1f)
            )
            listOf(70, 80, 90).forEach { preset ->
                val selected = warningPercentInput.toIntOrNull() == preset
                Text(
                    text = "$preset%",
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) Wave8AccentBlue else HuangguoColors.SurfaceElevated)
                        .clickable {
                            warningPercentInput = preset.toString()
                            validationError = null
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(Wave8ControlShape)
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "超限硬熔断拦截",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "触发月度或项目预算上限时阻止继续发起云端计费任务",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Switch(
                checked = hardStopEnabled,
                onCheckedChange = { hardStopEnabled = it },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Wave8AccentBlue
                )
            )
        }

        if (!validationError.isNullOrBlank()) {
            Text(
                text = validationError.orEmpty(),
                color = HuangguoColors.ErrorInk,
                fontSize = 11.5.sp
            )
        }

        Button(
            onClick = {
                val monthly = parseBudgetInput(monthlyInput)
                val project = parseBudgetInput(projectInput)
                val warningPct = warningPercentInput.trim().toIntOrNull()
                when {
                    monthly == null -> validationError = "月度预算上限格式无效，请输入非负数字"
                    project == null -> validationError = "项目预算上限格式无效，请输入非负数字"
                    hardStopEnabled && !hasCap -> validationError = "开启硬拦截需设置至少一项大于 0 的上限"
                    warningPct == null ||
                        warningPct !in CostGovernanceConfig.MIN_WARNING_THRESHOLD_PERCENT..CostGovernanceConfig.MAX_WARNING_THRESHOLD_PERCENT ->
                        validationError = "预警阈值需在 ${CostGovernanceConfig.MIN_WARNING_THRESHOLD_PERCENT}% ~ ${CostGovernanceConfig.MAX_WARNING_THRESHOLD_PERCENT}% 之间"
                    else -> {
                        validationError = null
                        onSaveCostGovernanceConfig(
                            CostGovernanceConfig(
                                monthlyBudgetCapCny = monthly,
                                projectBudgetCapCny = project,
                                warningThresholdPercent = warningPct,
                                hardStopEnabled = hardStopEnabled
                            ).sanitized()
                        )
                    }
                }
            },
            shape = Wave8ControlShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = Wave8AccentBlue,
                contentColor = Color.White
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "保存成本治理配置",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        HorizontalDivider(color = Wave8CardBorder)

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
