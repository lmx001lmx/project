package com.huangguo.drama.ui.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

@Composable
internal fun ToolConcurrencyMonitorSection(
    summary: ToolStatusSummary,
    recentInvocations: List<AgentToolInvocation>,
    onInspectTool: (AgentToolInvocation) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "成功",
                value = summary.succeeded,
                valueColor = HuangguoColors.EmeraldDone
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "运行中",
                value = summary.running,
                valueColor = HuangguoColors.MangoGold
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "待审批",
                value = summary.waitingApproval,
                valueColor = HuangguoColors.MangoAmber
            )
            ToolStatTile(
                modifier = Modifier.weight(1f),
                label = "失败",
                value = summary.failed,
                valueColor = HuangguoColors.CrimsonHot
            )
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = HuangguoColors.SurfaceCard,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "多槽位并发与活跃工具条",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextPrimary
                    )
                    Text(
                        text = if (summary.total == 0) {
                            "空闲"
                        } else {
                            "共 ${summary.total} 次调用"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = HuangguoColors.TextMuted
                    )
                }

                AgentToolConcurrencyBar(
                    summary = summary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(14.dp)
                )

                ConcurrencyLegendRow()

                if (recentInvocations.isEmpty()) {
                    Text(
                        text = "尚未产生总脑工具调用，发起小说解析或分镜制作后将在此实时显示槽位状态。",
                        fontSize = 11.5.sp,
                        color = HuangguoColors.TextMuted
                    )
                } else {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text(
                        text = "近期工具调用",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.TextSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recentInvocations.forEach { invocation ->
                            ToolInvocationRow(invocation) { onInspectTool(invocation) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStatTile(
    modifier: Modifier = Modifier,
    label: String,
    value: Int,
    valueColor: Color
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = value.toString(),
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold,
                color = valueColor
            )
            Text(
                text = label,
                fontSize = 11.sp,
                color = HuangguoColors.TextMuted
            )
        }
    }
}

/**
 * 对齐参考实现 ConcurrencyBar 的分段色块条：
 * 调用数 <= MAX_DISCRETE_SLOTS 时绘制独立圆角槽格，超出时自动切换为按比例连续分段条。
 */
@Composable
private fun AgentToolConcurrencyBar(
    summary: ToolStatusSummary,
    modifier: Modifier = Modifier
) {
    val barDesc = "工具调用状态：成功 ${summary.succeeded}，运行中 ${summary.running}，待审批 ${summary.waitingApproval}，失败 ${summary.failed}"
    Canvas(
        modifier = modifier.semantics {
            contentDescription = barDesc
        }
    ) {
        val width = size.width
        val height = size.height
        if (width <= 0f || height <= 0f) return@Canvas

        if (summary.total <= 0) {
            val gap = 4.dp.toPx()
            val slotW = (width - gap * (IDLE_PLACEHOLDER_SLOTS - 1)) / IDLE_PLACEHOLDER_SLOTS
            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            if (slotW > 0f) {
                for (i in 0 until IDLE_PLACEHOLDER_SLOTS) {
                    drawRoundRect(
                        color = HuangguoColors.SandContainer,
                        topLeft = Offset(i * (slotW + gap), 0f),
                        size = Size(slotW, height),
                        cornerRadius = radius
                    )
                }
            }
            return@Canvas
        }

        if (summary.total <= MAX_DISCRETE_SLOTS) {
            val gap = 3.dp.toPx()
            val slotW = (width - gap * (summary.total - 1)) / summary.total
            val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            if (slotW > 0f) {
                summary.orderedSlots.forEachIndexed { index, status ->
                    drawRoundRect(
                        color = toolStatusColor(status),
                        topLeft = Offset(index * (slotW + gap), 0f),
                        size = Size(slotW, height),
                        cornerRadius = radius
                    )
                }
                return@Canvas
            }
        }

        // 超出离散槽位上限：按比例连续分段绘制
        val fullRadius = CornerRadius(height / 2f, height / 2f)
        drawRoundRect(
            color = HuangguoColors.SandContainer,
            topLeft = Offset.Zero,
            size = Size(width, height),
            cornerRadius = fullRadius
        )
        val totalF = summary.total.toFloat()
        val segments = listOf(
            summary.succeeded to HuangguoColors.EmeraldDone,
            summary.running to HuangguoColors.MangoGold,
            summary.waitingApproval to HuangguoColors.MangoAmber,
            summary.failed to HuangguoColors.CrimsonHot,
            summary.pending to HuangguoColors.SandHigh
        )
        var cursorX = 0f
        segments.forEach { (count, color) ->
            if (count > 0) {
                val segW = (width * (count / totalF)).coerceAtMost(width - cursorX)
                if (segW > 0f) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(cursorX, 0f),
                        size = Size(segW, height),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                    cursorX += segW
                }
            }
        }
    }
}

@Composable
private fun ConcurrencyLegendRow() {
    val items = listOf(
        "成功" to HuangguoColors.EmeraldDone,
        "运行中" to HuangguoColors.MangoGold,
        "待审批" to HuangguoColors.MangoAmber,
        "失败" to HuangguoColors.CrimsonHot
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items.forEach { (label, color) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(color)
                )
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted
                )
            }
        }
    }
}

@Composable
private fun ToolInvocationRow(invocation: AgentToolInvocation, onClick: () -> Unit) {
    val (pillText, pillBg, pillFg) = when (invocation.status) {
        ToolCallStatus.SUCCEEDED -> Triple("成功", HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone)
        ToolCallStatus.RUNNING -> Triple("运行中", HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold)
        ToolCallStatus.WAITING_APPROVAL -> Triple("待审批", HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk)
        ToolCallStatus.FAILED -> Triple("失败", HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk)
        ToolCallStatus.PENDING -> Triple("排队中", HuangguoColors.SandContainer, HuangguoColors.TextMuted)
    }
    val detailParts = buildList {
        if (invocation.summary.isNotBlank()) add(invocation.summary.trim())
        if (invocation.costDeltaCny > 0.0) {
            add(String.format(Locale.US, "¥%.2f", invocation.costDeltaCny))
        }
        if (invocation.finishedAtMs > invocation.startedAtMs && invocation.startedAtMs > 0L) {
            val sec = ((invocation.finishedAtMs - invocation.startedAtMs) / 1000L).coerceAtLeast(1L)
            add("${sec}s")
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(toolStatusColor(invocation.status))
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = invocation.displayTitle.ifBlank { invocation.toolName },
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = HuangguoColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (detailParts.isNotEmpty()) {
                Text(
                    text = detailParts.joinToString(" · "),
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(pillBg)
                .padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text = pillText,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = pillFg
            )
        }
    }
}
