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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
