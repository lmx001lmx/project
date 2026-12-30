package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.StorageUsageReport
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException

@Composable
internal fun LocalStorageUsageSection(
    onInspectStorageUsage: (suspend () -> StorageUsageReport)?,
    refreshKey: Any?,
    onNotice: (String) -> Unit
) {
    var storageReport by remember { mutableStateOf<StorageUsageReport?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    val inspector by androidx.compose.runtime.rememberUpdatedState(onInspectStorageUsage)
    androidx.compose.runtime.LaunchedEffect(refreshKey) {
        isLoading = true
        loadError = null
        try {
            storageReport = inspector?.invoke()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "未知错误"
            loadError = msg
            onNotice("扫描存储占用失败：$msg")
        } finally {
            isLoading = false
        }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "本地存储占用",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            val report = storageReport
            Text(
                text = when {
                    isLoading -> "正在统计占用…"
                    loadError != null -> "统计失败"
                    report != null -> "共 ${formatByteSize(report.totalBytes)} · ${report.fileCount} 文件"
                    else -> "暂无数据"
                },
                color = when {
                    isLoading -> HuangguoColors.TextMuted
                    loadError != null -> HuangguoColors.ErrorInk
                    report != null -> HuangguoColors.MangoGold
                    else -> HuangguoColors.TextMuted
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        storageReport?.let { report ->
            val safeTotal = report.totalBytes.coerceAtLeast(1L)
            val breakdown = listOf(
                Triple("导出文件", report.exportedVideosBytes, HuangguoColors.MangoGold),
                Triple("分镜素材", report.shotClipsBytes, HuangguoColors.SkyProcessing),
                Triple("视觉素材", report.visualAssetsBytes, HuangguoColors.EmeraldDone),
                Triple("音频素材", report.audioBytes, HuangguoColors.MangoAmber),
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
                            text = "${formatByteSize(bytes)} ($pct%)",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

    }
}
