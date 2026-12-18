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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.agent.AgentChatMessage
import com.huangguo.drama.agent.AgentToolInvocation
import com.huangguo.drama.agent.ToolCallStatus
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.ui.comic.ComicChatResultCard
import com.huangguo.drama.ui.comic.ComicThumbnail
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun UserMessageBubble(
    message: AgentChatMessage,
    onCopy: () -> Unit,
    onReuse: () -> Unit,
    onRetry: (() -> Unit)?
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 308.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(HuangguoColors.UserBubbleBg)
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Text(
                text = message.content,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.5.sp,
                lineHeight = 21.sp
            )
            Row {
                TextButton(onClick = onCopy) { Text("复制") }
                TextButton(onClick = onReuse) { Text("填入草稿") }
                if (onRetry != null) TextButton(onClick = onRetry) { Text("重发") }
            }
        }
    }
}

@Composable
internal fun SystemNoticePill(content: String) {
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = content,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(HuangguoColors.SurfaceElevated)
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

@Composable
internal fun DirectorMessageCard(
    message: AgentChatMessage,
    onCopy: () -> Unit,
    onRegenerate: (() -> Unit)?,
    onInspectTool: (AgentToolInvocation) -> Unit = {},
    onOpenComicReader: (chapterId: String) -> Unit = {},
    liveChapters: List<ComicChapterSummary>,
    onOpenComicPanel: (ComicThumbnail) -> Unit,
    onExportComicPdf: (chapterId: String) -> Unit = {},
    onShareComic: ((chapterId: String, paths: List<String>) -> Unit)? = null,
    onJumpToApproval: (() -> Unit)? = null,
) {
    var thinkingExpanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val formattedContent = remember(message.content) { formatCleanProse(message.content) }
    val timeLabel = remember(message.createdAtMs) {
        runCatching {
            SimpleDateFormat("HH:mm", Locale.US).format(Date(message.createdAtMs))
        }.getOrDefault("")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Card header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(HuangguoColors.MangoGradient),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HuangguoIcons.AutoAwesome,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(12.dp)
                )
            }
            Text(
                text = "AI 漫画主编",
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            if (timeLabel.isNotBlank()) {
                Text(
                    text = timeLabel,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }

        // Collapsible Director Thinking section
        if (message.reasoningContent.isNotBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { thinkingExpanded = !thinkingExpanded }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "导演思考",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = if (thinkingExpanded) {
                            Icons.Rounded.KeyboardArrowUp
                        } else {
                            Icons.Rounded.KeyboardArrowDown
                        },
                        contentDescription = if (thinkingExpanded) "收起思考" else "展开思考",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (thinkingExpanded) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    Text(
                        text = message.reasoningContent.trim(),
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        // Prose content
        if (message.content.isNotBlank()) {
            Text(
                text = formattedContent,
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                lineHeight = 21.sp
            )
        }

        if (message.content.isNotBlank() || onRegenerate != null) {
            Row {
                if (message.content.isNotBlank()) TextButton(onClick = onCopy) { Text("复制") }
                if (onRegenerate != null) TextButton(onClick = onRegenerate) { Text("重新生成") }
            }
        }

        // Inline Tool Execution Cards
        if (message.toolInvocations.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                message.toolInvocations.forEach { invocation ->
                    InlineToolInvocationCard(
                        invocation = invocation,
                        onOpenDetail = { onInspectTool(invocation) },
                        onJumpToApproval = onJumpToApproval
                    )
                }
            }
        }

        val comicCardModel = remember(message.toolInvocations) {
            latestComicResultCard(message.toolInvocations)
        }
        if (comicCardModel != null && comicCardModel.isAvailable(liveChapters)) {
            ComicChatResultCard(
                model = comicCardModel,
                onOpenReader = onOpenComicReader,
                onOpenPanel = onOpenComicPanel,
                onExportPdf = onExportComicPdf,
                onShareComic = onShareComic,
            )
        }
    }
}

@Composable
private fun InlineToolInvocationCard(
    invocation: AgentToolInvocation,
    onOpenDetail: () -> Unit = {},
    onJumpToApproval: (() -> Unit)? = null
) {
    var expanded by rememberSaveable(invocation.id) { mutableStateOf(false) }
    val hasExpandableDetails = invocation.summary.isNotBlank() || invocation.artifactPaths.isNotEmpty()
    val elapsedText = remember(invocation.startedAtMs, invocation.finishedAtMs) {
        formatToolElapsed(invocation.startedAtMs, invocation.finishedAtMs)
    }

    val (badgeBg, badgeFg, badgeLabel) = when (invocation.status) {
        ToolCallStatus.PENDING -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextMuted, "排队中")
        ToolCallStatus.RUNNING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "执行中")
        ToolCallStatus.SUCCEEDED -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已完成")
        ToolCallStatus.FAILED -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "失败")
        ToolCallStatus.WAITING_APPROVAL -> Triple(HuangguoColors.WarningSoftBg, HuangguoColors.WarningInk, "待确认")
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenDetail() }
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (invocation.status) {
                ToolCallStatus.RUNNING -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = HuangguoColors.MangoGold
                    )
                }

                ToolCallStatus.SUCCEEDED -> {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = HuangguoColors.EmeraldDone,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.FAILED -> {
                    Icon(
                        imageVector = Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = HuangguoColors.CrimsonHot,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.WAITING_APPROVAL -> {
                    Icon(
                        imageVector = HuangguoIcons.Pause,
                        contentDescription = null,
                        tint = HuangguoColors.FlameOrange,
                        modifier = Modifier.size(15.dp)
                    )
                }

                ToolCallStatus.PENDING -> {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(HuangguoColors.TextMuted)
                    )
                }
            }

            Text(
                text = invocation.displayTitle.ifBlank { invocation.toolName },
                color = HuangguoColors.TextPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            if (elapsedText.isNotBlank()) {
                Text(
                    text = elapsedText,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }

            if (invocation.status == ToolCallStatus.WAITING_APPROVAL && onJumpToApproval != null) {
                Text(
                    text = "去确认",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .clickable { onJumpToApproval() }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            Text(
                text = badgeLabel,
                color = badgeFg,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(badgeBg)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )

            if (hasExpandableDetails) {
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = if (expanded) "收起摘要" else "展开摘要",
                    tint = HuangguoColors.TextMuted,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .clickable { expanded = !expanded }
                        .padding(2.dp)
                )
            }
        }

        if (expanded && hasExpandableDetails) {
            HorizontalDivider(color = HuangguoColors.BorderSubtle)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 240.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (invocation.summary.isNotBlank()) {
                    Text(
                        text = invocation.summary,
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }
                if (invocation.artifactPaths.isNotEmpty()) {
                    Text(
                        text = "已产出 ${invocation.artifactPaths.size} 项媒体资产",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }
}

private fun formatToolElapsed(startedAtMs: Long, finishedAtMs: Long): String {
    if (startedAtMs <= 0L || finishedAtMs <= startedAtMs) return ""
    val elapsedMs = finishedAtMs - startedAtMs
    return when {
        elapsedMs < 1000L -> "${elapsedMs}ms"
        elapsedMs < 60_000L -> String.format(Locale.US, "%.1fs", elapsedMs / 1000.0)
        else -> {
            val mins = elapsedMs / 60_000L
            val secs = (elapsedMs % 60_000L) / 1000L
            "${mins}m${secs}s"
        }
    }
}

private fun formatCleanProse(raw: String): AnnotatedString {
    val lines = raw.trim().lines()
    return buildAnnotatedString {
        lines.forEachIndexed { lineIndex, originalLine ->
            val cleanedLine = originalLine
                .replace(Regex("^#{1,6}\\s+"), "")
                .replace(Regex("^[-*]\\s+"), "• ")
            var cursor = 0
            val boldPattern = Regex("\\*\\*(.+?)\\*\\*")
            boldPattern.findAll(cleanedLine).forEach { match ->
                if (match.range.first > cursor) {
                    append(cleanedLine.substring(cursor, match.range.first).replace("`", ""))
                }
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)) {
                    append(match.groupValues[1].replace("`", ""))
                }
                cursor = match.range.last + 1
            }
            if (cursor < cleanedLine.length) {
                append(cleanedLine.substring(cursor).replace("`", ""))
            }
            if (lineIndex < lines.lastIndex) {
                append("\n")
            }
        }
    }
}
