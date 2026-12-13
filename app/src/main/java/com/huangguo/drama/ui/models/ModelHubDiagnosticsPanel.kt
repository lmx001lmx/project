package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ActualCostLedgerSummary
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.pendingModelCharges
import com.huangguo.drama.data.reconcileModelCharge
import com.huangguo.drama.data.remote.BudgetLedgerCoordinator
import com.huangguo.drama.data.remote.BudgetReservation
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.data.LedgerGroupSummary
import com.huangguo.drama.data.ModelCallStats
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.data.local.WatchHistoryEntity
import com.huangguo.drama.data.remote.CircuitState
import com.huangguo.drama.data.remote.PreflightCheckItem
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.PreflightStatus
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.DeviceCodecDiagnostics
import com.huangguo.drama.media.DeviceCodecReport
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.work.BackgroundNetworkPolicy
import com.huangguo.drama.work.BackgroundWorkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun ProductionProfilePresetCard(
    onApplyProfilePreset: (suspend (ProductionProfilePreset) -> Result<String>)?,
    onExportSanitizedConfig: (suspend () -> String)?,
    onImportConfigJson: (suspend (String) -> Result<Int>)?,
    onConcurrencyUpdated: (Int) -> Unit,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val hubClipboard = LocalClipboardManager.current
    var isApplyingPreset by remember { mutableStateOf(false) }
    var isConfigTransferExpanded by remember { mutableStateOf(false) }
    var configTransferJson by remember { mutableStateOf("") }
    var isConfigTransferBusy by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "一键生产档位",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isApplyingPreset) "切换中..." else "按场景快速配置",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProductionProfilePreset.entries.forEach { preset ->
                val isCinema = preset == ProductionProfilePreset.CINEMA_PRODUCTION
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isCinema) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                        .border(
                            1.dp,
                            if (isCinema) HuangguoColors.MangoGold.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                            RoundedCornerShape(12.dp)
                        )
                        .clickable(enabled = !isApplyingPreset) {
                            val applier = onApplyProfilePreset
                            if (applier == null) {
                                onNotice("当前环境暂未接入生产档位切换服务")
                            } else {
                                scope.launch {
                                    isApplyingPreset = true
                                    try {
                                        applier(preset).onSuccess { msg ->
                                            onConcurrencyUpdated(if (preset == ProductionProfilePreset.DRAFT_LOW_COST) 1 else 3)
                                            onNotice(msg)
                                        }.onFailure { err ->
                                            onNotice("切换档位失败：${err.message ?: "未知错误"}")
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        onNotice("切换档位异常：${e.message ?: "未知错误"}")
                                    } finally {
                                        isApplyingPreset = false
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = preset.label,
                        color = if (isCinema) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = preset.description,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .clickable { isConfigTransferExpanded = !isConfigTransferExpanded }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "配置脱敏导出 / 导入",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = if (isConfigTransferExpanded) "收起" else "展开",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (isConfigTransferExpanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.InfoSoftBg)
                            .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isConfigTransferBusy) {
                                val exporter = onExportSanitizedConfig
                                if (exporter == null) {
                                    onNotice("当前环境暂未接入配置导出服务")
                                } else {
                                    scope.launch {
                                        isConfigTransferBusy = true
                                        try {
                                            val json = exporter()
                                            configTransferJson = json
                                            hubClipboard.setText(AnnotatedString(json))
                                            onNotice("已导出脱敏配置并复制到剪贴板")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onNotice("导出配置失败：${e.message ?: "未知错误"}")
                                        } finally {
                                            isConfigTransferBusy = false
                                        }
                                    }
                                }
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "导出脱敏配置",
                            color = HuangguoColors.SkyProcessing,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable(enabled = !isConfigTransferBusy) {
                                val importer = onImportConfigJson
                                val raw = configTransferJson.trim()
                                if (importer == null) {
                                    onNotice("当前环境暂未接入配置导入服务")
                                } else if (raw.isBlank()) {
                                    onNotice("请先粘贴要导入的配置 JSON")
                                } else {
                                    scope.launch {
                                        isConfigTransferBusy = true
                                        try {
                                            importer(raw).onSuccess { count ->
                                                onNotice("已成功导入 $count 项引擎配置")
                                            }.onFailure { err ->
                                                onNotice("导入配置失败：${err.message ?: "JSON 无效"}")
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onNotice("导入配置异常：${e.message ?: "未知错误"}")
                                        } finally {
                                            isConfigTransferBusy = false
                                        }
                                    }
                                }
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "导入配置 JSON",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                OutlinedTextField(
                    value = configTransferJson,
                    onValueChange = { configTransferJson = it },
                    label = { Text("引擎配置 JSON（脱敏）") },
                    minLines = 2,
                    maxLines = 5,
                    colors = hubFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
internal fun VideoEngineProbeAndConcurrencyCard(
    selectedConcurrency: Int,
    onSelectConcurrency: (Int) -> Unit,
    onSaveMaxVideoConcurrency: (suspend (Int) -> Unit)?,
    onProbeVideoConnectivity: (suspend () -> Result<String>)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isProbingVideoEngine by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "视频引擎连通性与并发限流",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "控制多镜并行生成数，防止云端接口触发 429 限流",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = "并发限流：",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
                listOf(1, 2, 3).forEach { level ->
                    val selected = selectedConcurrency == level
                    Text(
                        text = "$level",
                        color = if (selected) Color.White else HuangguoColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                            .border(
                                1.dp,
                                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                RoundedCornerShape(8.dp)
                            )
                            .clickable {
                                onSelectConcurrency(level)
                                val saver = onSaveMaxVideoConcurrency
                                if (saver != null) {
                                    scope.launch {
                                        try {
                                            saver(level)
                                            onNotice("已保存视频并发限流：$level 路")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            onNotice("保存并发限流失败：${e.message ?: "未知错误"}")
                                        }
                                    }
                                } else {
                                    onNotice("视频并发限流已切换为 $level 路")
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
        }

        ConnectivityProbeButton(
            idleLabel = "测试视频引擎连通性",
            probingLabel = "视频引擎连通性测试中...",
            isProbing = isProbingVideoEngine,
            onClick = {
                val probe = onProbeVideoConnectivity
                if (probe == null) {
                    onNotice("当前环境暂未接入视频引擎连通性探测服务")
                } else {
                    scope.launch {
                        isProbingVideoEngine = true
                        onNotice("正在测试当前默认视频引擎连通性...")
                        try {
                            probe().onSuccess { msg ->
                                onNotice("视频引擎连通性正常：$msg")
                            }.onFailure { err ->
                                onNotice("视频引擎连通性失败：${err.message ?: "请检查 API Key 与端点地址"}")
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            onNotice("视频引擎连通性异常：${e.message ?: "连接失败"}")
                        } finally {
                            isProbingVideoEngine = false
                        }
                    }
                }
            }
        )
    }
}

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

@Composable
internal fun ProductionPreflightCard(
    report: PreflightReport?,
    isRunning: Boolean,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onRunCheck: () -> Unit
) {
    val borderColor = when {
        report == null -> HuangguoColors.BorderSubtle
        report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot.copy(alpha = 0.65f)
        report.readyForCloudProduction -> HuangguoColors.EmeraldDone.copy(alpha = 0.65f)
        else -> HuangguoColors.MangoGold.copy(alpha = 0.55f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = HuangguoIcons.Speed,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "全链路联调体检",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Text(
                    text = if (report == null) {
                        "一键诊断编剧/生图/视频容灾/TTS/图床/对口型/提示词过审与跨集连续性"
                    } else {
                        "综合评分 ${report.overallScore}/100 · ${if (report.readyForCloudProduction) "云端出片就绪" else "本地演练/待修复"}"
                    },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isRunning) "体检中..." else "一键全链路体检",
                color = if (isRunning) HuangguoColors.TextMuted else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isRunning) HuangguoColors.SurfaceElevated else HuangguoColors.MangoGold)
                    .clickable(enabled = !isRunning) { onRunCheck() }
                    .padding(horizontal = 10.dp, vertical = 7.dp)
            )
        }

        if (report != null) {
            val scoreColor = when {
                report.overallScore >= 85 && report.readyForCloudProduction -> HuangguoColors.EmeraldDone
                report.items.any { it.status == PreflightStatus.ERROR } -> HuangguoColors.CrimsonHot
                else -> HuangguoColors.MangoGold
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .clickable { onToggleExpand() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "${report.overallScore}分",
                        color = scoreColor,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = report.summary,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 11.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isExpanded) "收起详情" else "展开详情",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (isExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    report.items.forEach { item ->
                        PreflightCheckItemRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun PreflightCheckItemRow(item: PreflightCheckItem) {
    val (badgeText, badgeColor, badgeBg) = when (item.status) {
        PreflightStatus.READY -> Triple("就绪", HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg)
        PreflightStatus.LOCAL_FALLBACK -> Triple("本地兜底", HuangguoColors.SkyProcessing, HuangguoColors.InfoSoftBg)
        PreflightStatus.WARN -> Triple("需注意", HuangguoColors.MangoGold, HuangguoColors.WarningSoftBg)
        PreflightStatus.ERROR -> Triple("错误", HuangguoColors.CrimsonHot, HuangguoColors.ErrorSoftBg)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.SurfaceDark)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${item.stage} · ${item.providerName}",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (item.latencyMs > 0L) {
                    Text(
                        text = "${item.latencyMs}ms",
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.sp
                    )
                }
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
        Text(
            text = item.detail,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        if (item.actionHint.isNotBlank()) {
            Text(
                text = "建议：${item.actionHint}",
                color = if (item.status == PreflightStatus.ERROR) HuangguoColors.CrimsonHot else HuangguoColors.MangoGold,
                fontSize = 10.sp
            )
        }
    }
}

@Composable
internal fun ApiCallStatsDashboardCard(modelCallStats: ModelCallStats) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "API 调用统计看板",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "成功 ${modelCallStats.successCount} · 失败 ${modelCallStats.failureCount}",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${modelCallStats.totalCalls}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text("总调用数", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${modelCallStats.successRatePercent}%",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text("成功率", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                    .padding(vertical = 8.dp, horizontal = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "${modelCallStats.avgDurationMs} ms",
                    color = HuangguoColors.SkyProcessing,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text("平均耗时", color = HuangguoColors.TextSecondary, fontSize = 10.5.sp)
            }
        }
    }
}

@Composable
internal fun TaskLogsHeaderRow(
    logCount: Int,
    onClearLogs: () -> Unit,
    onClearModelLogs: (suspend () -> Int)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isClearingLogs by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Icon(HuangguoIcons.Terminal, contentDescription = null, tint = HuangguoColors.SkyProcessing, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "模型调用日志监控 ($logCount)",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (isClearingLogs) "清空中..." else "清空日志",
            color = if (isClearingLogs) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(HuangguoColors.SurfaceCard)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                .clickable(enabled = !isClearingLogs) {
                    val clearSuspended = onClearModelLogs
                    if (clearSuspended != null) {
                        scope.launch {
                            isClearingLogs = true
                            try {
                                val count = clearSuspended()
                                onNotice(if (count > 0) "已清空 $count 条模型调用日志" else "模型调用日志已清空")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("清空日志失败：${e.message ?: "未知错误"}")
                            } finally {
                                isClearingLogs = false
                            }
                        }
                    } else {
                        onClearLogs()
                        onNotice("模型调用日志已清空")
                    }
                }
                .padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
internal fun TaskLogItemCard(
    log: TaskLogEntry,
    timeFormat: SimpleDateFormat
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "[${log.action}] ${log.providerName}",
                color = if (log.success) HuangguoColors.EmeraldDone else HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "${timeFormat.format(Date(log.timestamp))} · HTTP ${log.httpCode}",
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp
            )
        }
        Text(log.message, color = HuangguoColors.TextPrimary, fontSize = 12.sp)
        if (log.rawSnippet.isNotBlank()) {
            Text(log.rawSnippet, color = HuangguoColors.TextMuted, fontSize = 10.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun LegacyWatchHistoryArchiveCard(
    followedDramas: List<TheaterDramaItem>,
    validHistory: List<WatchHistoryEntity>,
    dramaMap: Map<String, TheaterDramaItem>,
    onPlayDrama: ((TheaterDramaItem) -> Unit)? = null,
    onResumeDrama: ((TheaterDramaItem, Int) -> Unit)? = null
) {
    var isLegacyHistoryExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { isLegacyHistoryExpanded = !isLegacyHistoryExpanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = HuangguoIcons.History,
                    contentDescription = null,
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "历史播放归档 (${followedDramas.size + validHistory.size})",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Text(
                text = if (isLegacyHistoryExpanded) "收起" else "展开",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        if (isLegacyHistoryExpanded) {
            followedDramas.forEach { drama ->
                val playHandler = onPlayDrama
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.SurfaceDark)
                        .then(
                            if (playHandler != null) {
                                Modifier.clickable { playHandler(drama) }
                            } else {
                                Modifier
                            }
                        )
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text("${drama.modelBadge} · 共${drama.updatedEpisodes}集", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                    }
                    if (playHandler != null) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = "预览", tint = HuangguoColors.MangoGold)
                    }
                }
            }
            validHistory.forEach { hist ->
                val drama = dramaMap[hist.dramaId]
                if (drama != null) {
                    val resumeHandler = onResumeDrama
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.SurfaceDark)
                            .then(
                                if (resumeHandler != null) {
                                    Modifier.clickable { resumeHandler(drama, hist.lastEpisodeNumber) }
                                } else {
                                    Modifier
                                }
                            )
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(drama.title, color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text("上次预览至第 ${hist.lastEpisodeNumber} 集", color = HuangguoColors.MangoGold, fontSize = 11.sp)
                        }
                        if (resumeHandler != null) {
                            Text("续播 >", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LocalStorageManagementCard(
    onInspectStorageUsage: (suspend () -> StorageUsageReport)?,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var isScanningStorage by remember { mutableStateOf(false) }
    var isCleaningStorage by remember { mutableStateOf(false) }
    var storageReport by remember { mutableStateOf<StorageUsageReport?>(null) }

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
            Text(
                text = "本地存储管理",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            val report = storageReport
            Text(
                text = if (report != null) {
                    "共 ${formatStorageMb(report.totalBytes)} · ${report.fileCount} 文件"
                } else {
                    "点击扫描统计占用"
                },
                color = if (report != null) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        storageReport?.let { report ->
            val safeTotal = report.totalBytes.coerceAtLeast(1L)
            val breakdown = listOf(
                Triple("成片导出", report.exportedVideosBytes, HuangguoColors.MangoGold),
                Triple("分镜片段", report.shotClipsBytes, HuangguoColors.SkyProcessing),
                Triple("视觉素材", report.visualAssetsBytes, HuangguoColors.EmeraldDone),
                Triple("配音音频", report.audioBytes, HuangguoColors.MangoAmber),
                Triple("临时缓存", report.tempFilesBytes, HuangguoColors.FlameOrange)
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                breakdown.forEach { (label, bytes, accentColor) ->
                    val pct = ((bytes.coerceAtLeast(0L) * 100.0) / safeTotal).toInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(accentColor)
                            )
                            Text(
                                text = label,
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = "${formatStorageMb(bytes)} ($pct%)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isScanningStorage) HuangguoColors.SurfaceElevated else HuangguoColors.InfoSoftBg)
                    .border(
                        1.dp,
                        if (isScanningStorage) HuangguoColors.BorderSubtle else HuangguoColors.SkyProcessing.copy(alpha = 0.4f),
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(enabled = !isScanningStorage) {
                        val inspector = onInspectStorageUsage
                        if (inspector == null) {
                            onNotice("当前环境暂未接入本地存储扫描服务")
                        } else {
                            scope.launch {
                                isScanningStorage = true
                                try {
                                    val report = inspector()
                                    storageReport = report
                                    onNotice("存储扫描完成：总计 ${formatStorageMb(report.totalBytes)}（${report.fileCount} 个文件）")
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onNotice("扫描存储占用失败：${e.message ?: "未知错误"}")
                                } finally {
                                    isScanningStorage = false
                                }
                            }
                        }
                    }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isScanningStorage) "扫描中..." else "扫描占用",
                    color = if (isScanningStorage) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isCleaningStorage) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                    .border(
                        1.dp,
                        if (isCleaningStorage) HuangguoColors.BorderSubtle else HuangguoColors.MangoGold.copy(alpha = 0.4f),
                        RoundedCornerShape(10.dp)
                    )
                    .clickable(enabled = !isCleaningStorage) {
                        val cleaner = onCleanupOrphanedTempFiles
                        if (cleaner == null) {
                            onNotice("当前环境暂未接入缓存清理服务")
                        } else {
                            scope.launch {
                                isCleaningStorage = true
                                try {
                                    cleaner().onSuccess { freedBytes ->
                                        onNotice("已清理孤立临时缓存：释放 ${formatStorageMb(freedBytes)}")
                                        onInspectStorageUsage?.let { inspector ->
                                            runCatching { inspector() }.onSuccess { updated ->
                                                storageReport = updated
                                            }
                                        }
                                    }.onFailure { err ->
                                        onNotice("清理孤立临时缓存失败：${err.message ?: "未知错误"}")
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onNotice("清理孤立临时缓存异常：${e.message ?: "未知错误"}")
                                } finally {
                                    isCleaningStorage = false
                                }
                            }
                        }
                    }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isCleaningStorage) "清理中..." else "清理孤立临时缓存",
                    color = if (isCleaningStorage) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun CrashLogDiagnosticsCard(
    lastCrashLog: String,
    onClearCrashLog: (() -> Unit)?,
    onNotice: (String) -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    var localClearedCrashLog by remember(lastCrashLog) { mutableStateOf(false) }
    val effectiveCrashLog = if (localClearedCrashLog) "" else lastCrashLog.trim()
    val hasCrash = effectiveCrashLog.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                1.dp,
                if (hasCrash) HuangguoColors.CrimsonHot.copy(alpha = 0.45f) else HuangguoColors.BorderSubtle,
                RoundedCornerShape(16.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "真机崩溃日志诊断",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (hasCrash) "捕获异常记录" else "状态健康",
                color = if (hasCrash) HuangguoColors.CrimsonHot else HuangguoColors.EmeraldDone,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (hasCrash) HuangguoColors.ErrorSoftBg else HuangguoColors.SuccessSoftBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            )
        }

        if (!hasCrash) {
            Text(
                text = "运行正常，无崩溃记录",
                color = HuangguoColors.EmeraldDone,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        } else {
            Text(
                text = effectiveCrashLog,
                color = HuangguoColors.TextSecondary,
                fontSize = 10.5.sp,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceDark)
                    .padding(10.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.InfoSoftBg)
                        .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable {
                            clipboardManager.setText(AnnotatedString(effectiveCrashLog))
                            onNotice("崩溃日志已复制到剪贴板")
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "复制崩溃日志",
                        color = HuangguoColors.SkyProcessing,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(HuangguoColors.ErrorSoftBg)
                        .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .clickable {
                            onClearCrashLog?.invoke()
                            localClearedCrashLog = true
                            onNotice("已清除真机崩溃日志")
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "清除日志",
                        color = HuangguoColors.CrimsonHot,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private fun formatStorageMb(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return String.format(Locale.US, "%.2f MB", safeBytes / (1024.0 * 1024.0))
}

@Composable
internal fun ActualCostLedgerCard(
    summary: ActualCostLedgerSummary?,
    onRefresh: (suspend () -> ActualCostLedgerSummary)?,
    onExportCsv: (suspend () -> Result<File>)?,
    onClear: (suspend () -> Int)?,
    onNotice: (String) -> Unit,
    repository: DramaRepository? = null
) {
    val scope = rememberCoroutineScope()
    var localSummary by remember(summary) { mutableStateOf(summary) }
    var isBusy by remember { mutableStateOf(false) }
    var isClearing by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val ledgerVersion by BudgetLedgerCoordinator.ledgerChanges.collectAsState()
    if (repository != null) {
        LaunchedEffect(repository, ledgerVersion) {
            if (onRefresh != null) runCatchingCancellable { onRefresh() }
                .onSuccess { localSummary = it }
                .onFailure { onNotice("账本刷新失败：${it.message}") }
        }
    }
    val data = localSummary

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "入账费用（含费率估算）",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = if (isBusy) "处理中..." else "刷新",
                color = if (isBusy) HuangguoColors.TextMuted else HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && onRefresh != null) {
                        val refresher = onRefresh ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                refreshTick++
                                localSummary = refresher()
                                onNotice("账本已刷新")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本刷新失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }

        if (repository != null) PendingModelCharges(repository, ledgerVersion, refreshTick, onNotice)
        Text("清空仅移除展示和导出明细，月度、项目和批次预算仍累计已花费用。",
            color = HuangguoColors.TextMuted, fontSize = 11.sp)
        if (data == null || data.entryCount == 0) {
            Text(
                text = "暂无入账记录。最终扣费以服务商账单为准。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LedgerKpiCell(
                    value = String.format(Locale.US, "¥%.2f", data.totalAmountCny),
                    label = "明细合计",
                    accent = HuangguoColors.MangoGold,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.succeededCount}",
                    label = "已受理",
                    accent = HuangguoColors.EmeraldDone,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.rejectedCount}",
                    label = "被拒绝",
                    accent = HuangguoColors.CrimsonHot,
                    modifier = Modifier.weight(1f)
                )
                LedgerKpiCell(
                    value = "${data.totalDurationSeconds}s",
                    label = "计费时长",
                    accent = HuangguoColors.SkyProcessing,
                    modifier = Modifier.weight(1f)
                )
            }

            LedgerGroupSection(title = "按项目", groups = data.byProject.take(5))
            LedgerGroupSection(title = "按章节", groups = data.byEpisode.take(5))
            LedgerGroupSection(title = "按引擎", groups = data.byProvider.take(5))

            if (data.recentEntries.isNotEmpty()) {
                Text(
                    text = "最近提交",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
                data.recentEntries.take(5).forEach { entry ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${fmt.format(Date(entry.timestamp))} · ${entry.providerName.ifBlank { entry.providerId }} · ${entry.outcome}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = String.format(Locale.US, "¥%.2f", entry.amountCny),
                            color = if (entry.amountCny > 0.0) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导出 CSV",
                color = if (isBusy || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isBusy && data != null && data.entryCount > 0 && onExportCsv != null) {
                        val exporter = onExportCsv ?: return@clickable
                        scope.launch {
                            isBusy = true
                            try {
                                val result = exporter()
                                result.fold(
                                    onSuccess = { file -> onNotice("账本已导出：${file.name}") },
                                    onFailure = { err -> onNotice("账本导出失败：${err.message ?: "未知错误"}") }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("账本导出失败：${e.message ?: "未知错误"}")
                            } finally {
                                isBusy = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
            Text(
                text = if (isClearing) "清空中..." else "清空明细",
                color = if (isClearing || data == null || data.entryCount == 0) HuangguoColors.TextMuted else HuangguoColors.CrimsonHot,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.ErrorSoftBg)
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable(enabled = !isClearing && data != null && data.entryCount > 0 && onClear != null) {
                        val clearer = onClear ?: return@clickable
                        scope.launch {
                            isClearing = true
                            try {
                                val removed = clearer()
                                localSummary = ActualCostLedgerSummary.EMPTY
                                onNotice("已移除 $removed 条明细，预算累计已保留")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onNotice("清空账本失败：${e.message ?: "未知错误"}")
                            } finally {
                                isClearing = false
                            }
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun PendingModelCharges(
    repository: DramaRepository, version: Long, refreshTick: Int, onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var charges by remember(repository) { mutableStateOf(emptyList<BudgetReservation>()) }
    var selected by remember(repository) { mutableStateOf<Pair<BudgetReservation, Boolean>?>(null) }
    var saving by remember(repository) { mutableStateOf(false) }
    var loadError by remember(repository) { mutableStateOf<String?>(null) }
    LaunchedEffect(repository, version, refreshTick) {
        runCatchingCancellable { repository.pendingModelCharges() }
            .onSuccess { charges = it; loadError = null }
            .onFailure { charges = emptyList(); loadError = "待核销记录读取失败：${it.message}" }
    }
    loadError?.let { Text(it, color = HuangguoColors.ErrorInk, fontSize = 12.sp) }
    if (charges.isNotEmpty()) {
        var visibleCount by remember(repository) { mutableIntStateOf(10) }
        Text("待核销的模型请求（${charges.size}）· 请先查验服务商账单", color = HuangguoColors.WarningInk, fontSize = 12.sp)
        val date = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
        charges.take(visibleCount).forEach { item ->
            Text("${item.label} · 预留 ¥${item.amountCny}\n${date.format(Date(item.createdAtMs))} · 项目 ${item.projectId}\n请求 ${item.id}",
                color = HuangguoColors.TextSecondary, fontSize = 12.sp)
            if (item.videoShotId.isNotBlank()) {
                Text("分镜 ${item.videoShotId} · " + if (item.acceptedTaskId.isBlank()) "无任务 ID，待查接单状态"
                    else "已接单 ${item.acceptedTaskId}，请从分镜续接原任务", fontSize = 12.sp)
            }
            Row {
                TextButton(enabled = !saving, onClick = { selected = item to true }) {
                    Text(if (item.videoShotId.isNotBlank()) "已扣费 / 绑定任务" else "已扣费")
                }
                if (item.acceptedTaskId.isBlank()) {
                    TextButton(enabled = !saving, onClick = { selected = item to false }) {
                        Text(if (item.videoShotId.isNotBlank()) "未接单且未扣费" else "未扣费")
                    }
                }
            }
        }
        if (visibleCount < charges.size) {
            TextButton(onClick = { visibleCount += 10 }) { Text("查看更多待核销请求（剩余 ${charges.size - visibleCount} 条）") }
        }
    }
    selected?.let { (item, charged) ->
        val video = item.videoShotId.isNotBlank()
        var taskId by remember(item.id, charged) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { if (!saving) selected = null },
            title = { Text(if (charged) "按预留金额补记费用？" else if (video) "确认服务商未接单且未扣费？" else "确认服务商未扣费？") },
            text = {
                val action = if (charged) "将按保留金额补账，不会再次调用模型。" else "将释放预留并允许重新提交该请求。"
                Column {
                    Text("${item.label} · ¥${item.amountCny}\n请求 ${item.id}\n$action")
                    if (video && charged && item.videoProviderId.isNotBlank()) {
                        Text("如需续接，填写供应商确认的原任务 ID，核销后到分镜继续。仅在确认任务已结束或已绑定时留空。")
                        OutlinedTextField(value = taskId, onValueChange = { taskId = it }, enabled = !saving,
                            singleLine = true, label = { Text("原任务 ID（可选）") },
                            placeholder = { Text(item.acceptedTaskId) })
                    }
                }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { selected = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            runCatchingCancellable { repository.reconcileModelCharge(item.id, charged, taskId).getOrThrow() }
                                .onSuccess { onNotice("已核销该笔预留") }
                                .onFailure { onNotice("核销失败：${it.message}") }
                        } finally {
                            saving = false
                            selected = null
                        }
                    }
                }) { Text("确认核销") }
            }
        )
    }
}

@Composable
private fun LedgerKpiCell(
    value: String,
    label: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(vertical = 8.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = accent,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(label, color = HuangguoColors.TextSecondary, fontSize = 10.sp)
    }
}

@Composable
private fun LedgerGroupSection(title: String, groups: List<LedgerGroupSummary>) {
    if (groups.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = title,
            color = HuangguoColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        groups.forEach { group ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = group.label,
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${group.succeededCount}笔 · ${String.format(Locale.US, "¥%.2f", group.amountCny)}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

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

@Composable
fun DeviceCodecDiagnosticsCard(
    report: DeviceCodecReport?,
    onRunProbe: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "设备硬件编解码体检",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "探测 H.264 / HEVC / AAC 硬编支持与安全合片上限",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
            Text(
                text = if (report == null) "检测本机编解码能力" else "重新检测",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .clickable { onRunProbe() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        if (report == null) {
            Text(
                text = "尚未检测本机编解码器，点击右侧按钮一键体检，自动给出 1080p/720p/540p 合片降级保护建议。",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        } else {
            val hasAnyHardwareVideo = report.hasHardwareH264 || report.hasHardwareHevc
            val statusBg = if (hasAnyHardwareVideo) HuangguoColors.SuccessSoftBg else HuangguoColors.WarningSoftBg
            val statusInk = if (hasAnyHardwareVideo) HuangguoColors.EmeraldDone else HuangguoColors.WarningInk
            val statusLabel = if (hasAnyHardwareVideo) "硬编加速可用" else "软编降级兜底"

            val recommendation = remember(report) {
                DeviceCodecDiagnostics.recommendSafeExportSpec(
                    report = report,
                    requestedWidth = 1920,
                    requestedHeight = 1080,
                    requestedFps = 60
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = statusLabel,
                    color = statusInk,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(statusBg)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
                Text(
                    text = "最高安全上限 ${report.maxSafeWidth}x${report.maxSafeHeight}@${report.maxSafeFps}fps",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val h264Status = when {
                    report.hasHardwareH264 -> Triple("硬编支持 (${report.h264Encoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.h264Encoders.isNotEmpty() -> Triple("仅软编 (${report.h264Encoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不可用", HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk)
                }
                val hevcStatus = when {
                    report.hasHardwareHevc -> Triple("硬编支持 (${report.hevcEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.hevcEncoders.isNotEmpty() -> Triple("仅软编 (${report.hevcEncoders.size})", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                    else -> Triple("不支持", HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary)
                }
                val hasHardwareAac = report.aacEncoders.any { it.isHardwareAccelerated }
                val aacStatus = when {
                    hasHardwareAac -> Triple("硬编支持 (${report.aacEncoders.size})", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
                    report.aacEncoders.isNotEmpty() -> Triple("软编可用 (${report.aacEncoders.size})", HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing)
                    else -> Triple("未检测到", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
                }

                CodecCapabilityBadgeCell(
                    label = "H.264",
                    status = h264Status.first,
                    badgeBg = h264Status.second,
                    badgeInk = h264Status.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "HEVC",
                    status = hevcStatus.first,
                    badgeBg = hevcStatus.second,
                    badgeInk = hevcStatus.third,
                    modifier = Modifier.weight(1f)
                )
                CodecCapabilityBadgeCell(
                    label = "AAC",
                    status = aacStatus.first,
                    badgeBg = aacStatus.second,
                    badgeInk = aacStatus.third,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningSoftBg else HuangguoColors.InsetSurface)
                    .border(
                        1.dp,
                        if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.FlameOrange.copy(alpha = 0.35f) else HuangguoColors.BorderSubtle,
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val adviceTitle = when {
                    !hasAnyHardwareVideo -> "合片降级建议：仅检测到软件编码器，建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps 导出"
                    recommendation.downgraded -> "合片降级建议：建议降级至 ${recommendation.recommendedWidth}x${recommendation.recommendedHeight}@${recommendation.recommendedFps}fps"
                    else -> "合片建议：支持 1920x1080@60fps 硬编直出，无需降级"
                }
                Text(
                    text = adviceTitle,
                    color = if (recommendation.downgraded || !hasAnyHardwareVideo) HuangguoColors.WarningInk else HuangguoColors.EmeraldDone,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = recommendation.reason,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.5.sp
                )
                Text(
                    text = report.summaryText,
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun CodecCapabilityBadgeCell(
    label: String,
    status: String,
    badgeBg: Color,
    badgeInk: Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 8.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = HuangguoColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = status,
            color = badgeInk,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(badgeBg)
                .padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}
