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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.huangguo.drama.ui.theme.HuangguoColors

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
                            val maxChars = 256 * 1024
                            val payload = if (effectiveCrashLog.length > maxChars) {
                                effectiveCrashLog.take(maxChars) + "\n...(日志已截断)"
                            } else {
                                effectiveCrashLog
                            }
                            runCatching {
                                clipboardManager.setText(AnnotatedString(payload))
                            }.onSuccess {
                                onNotice(if (effectiveCrashLog.length > maxChars) "崩溃日志已截断并复制到剪贴板" else "崩溃日志已复制到剪贴板")
                            }.onFailure {
                                onNotice("复制失败：日志过长或剪贴板不可用")
                            }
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
                if (onClearCrashLog != null) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(HuangguoColors.ErrorSoftBg)
                            .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                            .clickable {
                                onClearCrashLog()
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
}
