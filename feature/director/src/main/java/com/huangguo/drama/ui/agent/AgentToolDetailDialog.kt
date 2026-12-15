package com.huangguo.drama.ui.agent

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

/**
 * 方案 C「暖纸书卷」工具调用详情弹窗（对齐 Lg-android-shelz 的 showToolDetailDialog）。
 *
 * 清晰展示工具标题与内部名、状态徽章、耗时、费用变化、入参 JSON、执行结果与 payloadJson、
 * 以及产出的图片/视频资产路径（支持视频一键播放与一键复制）。
 */
@Composable
fun AgentToolDetailDialog(
    invocation: AgentToolInvocation,
    onDismiss: () -> Unit,
    onCopyText: (String) -> Unit,
    onPlayVideo: ((String) -> Unit)? = null
) {
    val displayTitle = invocation.displayTitle.ifBlank { invocation.toolName }.ifBlank { "工具调用" }
    val statusStyle = remember(invocation.status) { resolveToolStatusStyle(invocation.status) }
    val durationLabel = remember(invocation.startedAtMs, invocation.finishedAtMs, invocation.status) {
        formatInvocationDuration(invocation)
    }
    val costLabel = remember(invocation.costDeltaCny) {
        if (invocation.costDeltaCny > 0.0001) {
            "费用 +¥${String.format(Locale.US, "%.2f", invocation.costDeltaCny)}"
        } else {
            null
        }
    }
    val prettyArguments = remember(invocation.argumentsJson) {
        prettyFormatJsonOrText(invocation.argumentsJson)
    }
    val prettyPayload = remember(invocation.payloadJson) {
        prettyFormatJsonOrText(invocation.payloadJson)
    }
    val assetItems = remember(invocation.artifactPaths, invocation.previewVideoPath) {
        buildAssetEntries(
            artifactPaths = invocation.artifactPaths,
            previewVideoPath = invocation.previewVideoPath
        )
    }
    val copyableText = remember(invocation, displayTitle, statusStyle, durationLabel, costLabel, prettyArguments, prettyPayload, assetItems) {
        buildString {
            appendLine("工具：$displayTitle (${invocation.toolName})")
            appendLine("状态：${statusStyle.label} · $durationLabel")
            if (costLabel != null) {
                appendLine(costLabel)
            }
            if (prettyArguments.isNotBlank()) {
                appendLine()
                appendLine("【入参】")
                appendLine(prettyArguments)
            }
            if (invocation.summary.isNotBlank()) {
                appendLine()
                appendLine("【执行摘要】")
                appendLine(invocation.summary.trim())
            }
            if (prettyPayload.isNotBlank()) {
                appendLine()
                appendLine("【返回结果】")
                appendLine(prettyPayload)
            }
            if (assetItems.isNotEmpty()) {
                appendLine()
                appendLine("【产出资产】")
                assetItems.forEach { asset ->
                    appendLine("- [${asset.kindLabel}] ${asset.path}")
                }
            }
        }.trim()
    }

    StudioBottomSheet(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            // 顶部标题、内部名与关闭按钮
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = displayTitle,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (invocation.toolName.isNotBlank()) {
                            Text(
                                text = invocation.toolName,
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(HuangguoColors.SandContainer)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                        Text(
                            text = statusStyle.label,
                            color = statusStyle.textColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(statusStyle.bgColor)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // 耗时与费用元信息条
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = durationLabel,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium
                )
                if (costLabel != null) {
                    Text(
                        text = costLabel,
                        color = HuangguoColors.MangoAmber,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // 主体可滚动详情区
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. 入参摘要
                ToolDetailSectionHeader(title = "入参摘要")
                ToolDetailCodeBox(
                    text = prettyArguments.ifBlank { "（无入参）" },
                    maxHeightDp = 160
                )

                // 2. 执行结果与 payloadJson
                ToolDetailSectionHeader(title = "执行结果")
                if (invocation.summary.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.ObsidianBg)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = invocation.summary.trim(),
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                lineHeight = 19.sp
                            )
                        }
                    }
                }
                if (prettyPayload.isNotBlank() || invocation.summary.isBlank()) {
                    ToolDetailCodeBox(
                        text = prettyPayload.ifBlank { "（无返回内容）" },
                        maxHeightDp = 220
                    )
                }

                // 3. 产出资产列表
                if (assetItems.isNotEmpty()) {
                    ToolDetailSectionHeader(title = "产出资产（${assetItems.size}）")
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        assetItems.forEach { asset ->
                            ToolDetailAssetRow(
                                asset = asset,
                                onPlayVideo = onPlayVideo
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // 底部按钮栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onCopyText(copyableText) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = HuangguoColors.TextPrimary
                    )
                ) {
                    Text("复制结果", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(modifier = Modifier.size(8.dp))
                Button(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    )
                ) {
                    Text("关闭", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
