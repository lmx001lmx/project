package com.huangguo.drama.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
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
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun ToolDetailSectionHeader(title: String) {
    Text(
        text = title,
        color = HuangguoColors.TextPrimary,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.Bold
    )
}

@Composable
internal fun ToolDetailCodeBox(
    text: String,
    maxHeightDp: Int
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp, max = maxHeightDp.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        SelectionContainer {
            Text(
                text = text,
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
internal fun ToolDetailAssetRow(
    asset: ToolAssetEntry,
    onPlayVideo: ((String) -> Unit)?
) {
    val fileName = remember(asset.path) {
        asset.path.substringAfterLast('/').substringAfterLast('\\').ifBlank { asset.path }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = asset.kindLabel,
            color = if (asset.isVideo) HuangguoColors.MangoGold else HuangguoColors.EmeraldDone,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (asset.isVideo) HuangguoColors.AccentSoftBg else HuangguoColors.SuccessSoftBg)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = fileName,
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = asset.path,
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (asset.isVideo && onPlayVideo != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.MangoGold)
                    .clickable { onPlayVideo(asset.path) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "播放视频",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "播放",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

internal data class ToolStatusBadgeStyle(
    val label: String,
    val bgColor: Color,
    val textColor: Color
)

internal data class ToolAssetEntry(
    val path: String,
    val isVideo: Boolean,
    val kindLabel: String
)

internal fun resolveToolStatusStyle(status: ToolCallStatus): ToolStatusBadgeStyle = when (status) {
    ToolCallStatus.PENDING -> ToolStatusBadgeStyle(
        label = "排队中",
        bgColor = HuangguoColors.SandContainer,
        textColor = HuangguoColors.TextSecondary
    )
    ToolCallStatus.RUNNING -> ToolStatusBadgeStyle(
        label = "执行中",
        bgColor = HuangguoColors.AccentSoftBg,
        textColor = HuangguoColors.MangoGold
    )
    ToolCallStatus.SUCCEEDED -> ToolStatusBadgeStyle(
        label = "已完成",
        bgColor = HuangguoColors.SuccessSoftBg,
        textColor = HuangguoColors.EmeraldDone
    )
    ToolCallStatus.FAILED -> ToolStatusBadgeStyle(
        label = "执行失败",
        bgColor = HuangguoColors.ErrorSoftBg,
        textColor = HuangguoColors.ErrorInk
    )
    ToolCallStatus.WAITING_APPROVAL -> ToolStatusBadgeStyle(
        label = "待审批",
        bgColor = HuangguoColors.WarningSoftBg,
        textColor = HuangguoColors.WarningInk
    )
}

internal fun formatInvocationDuration(invocation: AgentToolInvocation): String {
    if (invocation.finishedAtMs <= 0L) {
        return when (invocation.status) {
            ToolCallStatus.RUNNING -> "耗时：执行中…"
            ToolCallStatus.PENDING -> "耗时：等待开始"
            ToolCallStatus.WAITING_APPROVAL -> "耗时：等待审批"
            else -> "耗时：—"
        }
    }
    val elapsedMs = (invocation.finishedAtMs - invocation.startedAtMs).coerceAtLeast(0L)
    return when {
        elapsedMs < 1000L -> "耗时：${elapsedMs}ms"
        elapsedMs < 60_000L -> "耗时：${String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)}"
        else -> {
            val totalSeconds = elapsedMs / 1000L
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            "耗时：${minutes}m ${seconds}s"
        }
    }
}

internal fun prettyFormatJsonOrText(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        when {
            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
            else -> trimmed
        }
    }.getOrDefault(trimmed)
}

internal fun buildAssetEntries(
    artifactPaths: List<String>,
    previewVideoPath: String?
): List<ToolAssetEntry> {
    val ordered = LinkedHashSet<String>()
    val normalizedPreview = previewVideoPath?.trim().orEmpty()
    if (normalizedPreview.isNotEmpty()) {
        ordered.add(normalizedPreview)
    }
    artifactPaths.forEach { path ->
        val trimmed = path.trim()
        if (trimmed.isNotEmpty()) {
            ordered.add(trimmed)
        }
    }
    return ordered.map { path ->
        val ext = path.substringAfterLast('.', "").lowercase(Locale.US)
        val isVideo = path == normalizedPreview || ext in setOf("mp4", "mov", "mkv", "webm", "m4v")
        val isImage = ext in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
        val kindLabel = when {
            isVideo -> "视频"
            isImage -> "图片"
            else -> "资产"
        }
        ToolAssetEntry(path = path, isVideo = isVideo, kindLabel = kindLabel)
    }
}
