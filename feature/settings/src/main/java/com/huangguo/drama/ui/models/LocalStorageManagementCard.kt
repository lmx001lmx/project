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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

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

private fun formatStorageMb(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return String.format(Locale.US, "%.2f MB", safeBytes / (1024.0 * 1024.0))
}
