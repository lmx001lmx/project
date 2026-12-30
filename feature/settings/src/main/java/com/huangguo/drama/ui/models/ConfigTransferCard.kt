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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun ConfigOverwriteDialog(
    encrypted: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (encrypted) "恢复加密备份？" else "导入配置 JSON？") },
        text = {
            Text(
                if (encrypted) {
                    "备份中的工作台模型、图床、密钥和默认路由会覆盖本机对应配置。若备份含 Agent 配置，还会替换模型库、四槽绑定、独立密钥和角色定妆确认设置。项目数据不受影响。"
                } else {
                    "JSON 中的工作台模型、图床和默认路由会覆盖本机对应配置。密钥可能被替换，切换服务地址时不会沿用原密钥。请确认配置来源可信。"
                }
            )
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text(if (encrypted) "确认恢复" else "确认导入") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun ConfigTransferSection(
    onExportSanitizedConfig: (suspend () -> String)?,
    onImportConfigJson: (suspend (String) -> Result<Int>)?,
    onNotice: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val hubClipboard = LocalClipboardManager.current
    var isConfigTransferExpanded by remember { mutableStateOf(false) }
    var configTransferJson by remember { mutableStateOf("") }
    var isConfigTransferBusy by remember { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<String?>(null) }

    if (pendingImport != null) {
        ConfigOverwriteDialog(
            encrypted = false,
            onDismiss = { pendingImport = null },
            onConfirm = confirm@{
                val raw = pendingImport ?: return@confirm
                pendingImport = null
                val importer = onImportConfigJson ?: return@confirm
                isConfigTransferBusy = true
                scope.launch {
                    try {
                        importer(raw).onSuccess { count ->
                            configTransferJson = ""
                            onNotice("已成功导入 $count 项引擎配置")
                        }.onFailure {
                            onNotice("导入配置失败，请检查 JSON 内容和设备存储")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onNotice("导入配置异常，请检查 JSON 内容和设备存储")
                    } finally {
                        isConfigTransferBusy = false
                    }
                }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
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
                                    isConfigTransferBusy = true
                                    scope.launch {
                                        try {
                                            val json = exporter()
                                            configTransferJson = json
                                            val copied = runCatching {
                                                hubClipboard.setText(AnnotatedString(json))
                                            }.isSuccess
                                            onNotice(
                                                if (copied) "已导出脱敏配置并复制到剪贴板"
                                                else "已导出脱敏配置（剪贴板复制失败，请手动复制下方内容）"
                                            )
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
                                    pendingImport = raw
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
