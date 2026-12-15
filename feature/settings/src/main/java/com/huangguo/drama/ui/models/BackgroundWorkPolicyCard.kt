package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun BackgroundWorkPolicyCard(
    policy: BackgroundWorkPolicy,
    onSave: (suspend (BackgroundWorkPolicy) -> Unit)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var network by remember(policy) { mutableStateOf(policy.network) }
    var requireCharging by remember(policy) { mutableStateOf(policy.requireCharging) }
    var requireBatteryNotLow by remember(policy) { mutableStateOf(policy.requireBatteryNotLow) }
    var minBatteryPercent by remember(policy) { mutableIntStateOf(policy.minBatteryPercent) }
    var isSaving by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "后台运行约束",
            color = HuangguoColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "控制后台批量出片何时可以启动。队列中的「忽略充电限制立即运行」只会放开充电与电量限制，网络策略始终生效。",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )

        Text("网络策略", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BackgroundNetworkPolicy.entries.forEach { option ->
                val selected = network == option
                Text(
                    text = option.label,
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { network = option }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Text("电量策略", color = HuangguoColors.TextSecondary, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PolicyToggleChip(
                label = "仅充电时运行",
                selected = requireCharging,
                onClick = { requireCharging = !requireCharging },
                modifier = Modifier.weight(1f)
            )
            PolicyToggleChip(
                label = "电量不低才运行",
                selected = requireBatteryNotLow,
                onClick = { requireBatteryNotLow = !requireBatteryNotLow },
                modifier = Modifier.weight(1f)
            )
        }

        Text(
            text = "运行期最低电量：$minBatteryPercent%",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(10, 20, 30, 50).forEach { percent ->
                val selected = minBatteryPercent == percent
                Text(
                    text = "$percent%",
                    color = if (selected) Color.White else HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) HuangguoColors.SkyProcessing else HuangguoColors.SurfaceElevated)
                        .border(
                            1.dp,
                            if (selected) HuangguoColors.SkyProcessing else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(8.dp)
                        )
                        .clickable { minBatteryPercent = percent }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        Text(
            text = if (isSaving) "保存中..." else "保存后台约束",
            color = if (isSaving || onSave == null) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.AccentSoftBg)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                .clickable(enabled = !isSaving && onSave != null) {
                    val saver = onSave ?: return@clickable
                    scope.launch {
                        isSaving = true
                        try {
                            saver(
                                BackgroundWorkPolicy(
                                    network = network,
                                    requireCharging = requireCharging,
                                    requireBatteryNotLow = requireBatteryNotLow,
                                    minBatteryPercent = minBatteryPercent
                                ).sanitized()
                            )
                            onNotice("后台运行约束已保存，新入队任务立即生效")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("后台约束保存失败：${e.message ?: "未知错误"}")
                        } finally {
                            isSaving = false
                        }
                    }
                }
                .padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun PolicyToggleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Text(
        text = if (selected) "$label ✓" else label,
        color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
        fontSize = 11.sp,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceElevated)
            .border(
                1.dp,
                if (selected) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(8.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    )
}
