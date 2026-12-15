package com.huangguo.drama.ui.models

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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.ProductionProfilePreset
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
