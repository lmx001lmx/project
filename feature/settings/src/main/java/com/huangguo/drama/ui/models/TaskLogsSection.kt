package com.huangguo.drama.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import com.huangguo.drama.domain.model.TaskLogEntry
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date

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
