package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.OrphanedStorageReport
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun StorageCleanupDialog(message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清理文件？") },
        text = { Text("$message\n删除后无法恢复。") },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确认清理") } }
    )
}

@Composable
fun Wave8StorageAndDiagnosticsCard(
    state: Wave8StorageAndDiagnosticsUiState,
    onScanOrphanedStorage: () -> Unit,
    onCleanupOrphanedStorage: (OrphanedStorageReport) -> Unit,
    onExportDiagnosticBundle: () -> Unit,
    modifier: Modifier = Modifier,
    onInspectStorageUsage: (suspend () -> StorageUsageReport)? = null,
    onCleanupOrphanedTempFiles: (suspend () -> Result<Long>)? = null,
    onNotice: (String) -> Unit = {}
) {
    val report = state.storageReport
    val storageBusy = state.isScanningStorage || state.isCleaningStorage
    val canCleanup = !storageBusy && (report?.orphanedFileCount ?: 0) > 0
    var confirmCleanup by remember(report, storageBusy) { mutableStateOf(false) }
    if (confirmCleanup && canCleanup && report != null) {
        StorageCleanupDialog(
            message = "本次扫描共 ${report.orphanedFileCount} 个文件，预计可释放 ${formatByteSize(report.reclaimableBytes)}。" +
                "清理时会跳过已重新使用的文件。",
            onDismiss = { confirmCleanup = false },
            onConfirm = {
                if (confirmCleanup) {
                    confirmCleanup = false
                    onCleanupOrphanedStorage(report)
                }
            }
        )
    }

    Wave8StudioCard(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "存储巡检与故障诊断",
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "清理未引用的孤立媒体/临时缓存，并支持一键导出脱敏诊断 ZIP 包",
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(Wave8ControlShape)
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (report == null) {
                Text(
                    text = "尚未执行孤立存储巡检，点击下方按钮扫描可回收空间。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("可回收空间", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        Text(
                            text = formatByteSize(report.reclaimableBytes),
                            color = Wave8AccentBlue,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("待清理文件数", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        Text(
                            text = "${report.orphanedFileCount} 个",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = "孤立媒体 ${formatByteSize(report.orphanedTotalBytes)} · 临时文件 ${report.tempFileCount} 个 (${formatByteSize(report.tempTotalBytes)}) · 缓存 ${report.cacheFileCount} 个 (${formatByteSize(report.cacheTotalBytes)})",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }

            state.lastCleanupResult?.let { cleanup ->
                val failedSuffix = if (cleanup.failedPaths.isNotEmpty()) {
                    "（${cleanup.failedPaths.size} 个删除失败）"
                } else {
                    ""
                }
                Text(
                    text = "上次清理：已删除 ${cleanup.deletedFileCount} 个文件，释放 ${formatByteSize(cleanup.freedBytes)}$failedSuffix",
                    color = HuangguoColors.EmeraldDone,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onScanOrphanedStorage,
                enabled = !storageBusy,
                shape = Wave8ControlShape,
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = if (state.isScanningStorage) "扫描中..." else "扫描孤立文件",
                    color = Wave8AccentBlue,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Button(
                onClick = { confirmCleanup = true },
                enabled = canCleanup,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = if (state.isCleaningStorage) "清理中..." else "一键清理",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (onInspectStorageUsage != null || onCleanupOrphanedTempFiles != null) {
            HorizontalDivider(color = Wave8CardBorder)
            LocalStorageUsageSection(
                onInspectStorageUsage = onInspectStorageUsage,
                onCleanupOrphanedTempFiles = onCleanupOrphanedTempFiles,
                onNotice = onNotice
            )
        }

        HorizontalDivider(color = Wave8CardBorder)

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "一键脱敏诊断包 (.zip)",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "包含脱敏配置摘要、滚动崩溃日志与失败任务日志（自动剔除 API Key/Token）",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp
            )

            Button(
                onClick = onExportDiagnosticBundle,
                enabled = !state.isExportingDiagnostics,
                shape = Wave8ControlShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Wave8AccentBlue,
                    contentColor = Color.White
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.isExportingDiagnostics) "正在打包诊断日志..." else "导出诊断包 (.zip)",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            state.lastDiagnosticResult?.let { diag ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(Wave8ControlShape)
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, Wave8CardBorder, Wave8ControlShape)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = "已导出：${diag.zipFile.name} (${formatByteSize(diag.totalBytes)})",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "包含 ${diag.includedEntries.size} 个条目 · ${diag.crashLogCount} 份崩溃日志 · ${diag.failedTaskCount} 条失败任务",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp
                    )
                    Text(
                        text = diag.zipFile.absolutePath,
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (!state.statusMessage.isNullOrBlank()) {
            Wave8StatusBanner(
                message = state.statusMessage,
                isError = state.isError
            )
        }
    }
}
