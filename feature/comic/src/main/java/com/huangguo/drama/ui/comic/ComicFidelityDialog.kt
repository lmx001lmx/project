package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFidelityIssue
import com.huangguo.drama.comic.ComicFidelityIssueKind
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlin.math.roundToInt

/**
 * 原著章节原文与分镜对白核对及一键补救面板（Stage 1 Feature 02）。
 */
@Composable
internal fun ComicFidelityDialog(
    isBusy: Boolean,
    statusMessage: String = "",
    chapter: ComicChapter,
    novelFallbackText: String = "",
    onDismiss: () -> Unit,
    onJumpToPanel: (panelId: String) -> Unit,
    onFixIssue: (issue: ComicFidelityIssue) -> Unit,
    onRecheckFidelity: () -> Unit
) {
    val report = chapter.fidelityReport
    val issues = report?.issues.orEmpty()
    val effectiveNovelText = chapter.sourceNovelText.ifBlank { novelFallbackText }
    var selectedFilter by remember { mutableStateOf<ComicFidelityIssueKind?>(null) }
    var showOriginalNovelPane by remember { mutableStateOf(false) }

    val filteredIssues = remember(issues, selectedFilter) {
        if (selectedFilter == null) issues else issues.filter { it.kind == selectedFilter }
    }

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 660.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "原著对比与对白修复",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "第 ${chapter.chapterNumber} 话《${chapter.title}》",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                if (isBusy) {
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("正在复检或修复…", modifier = Modifier.padding(horizontal = 16.dp))
                }
                if (statusMessage.isNotBlank()) Text(statusMessage, modifier = Modifier.padding(16.dp), color = HuangguoColors.TextSecondary)
                // 覆盖率概览卡片
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val pct = ((report?.coverageRatio ?: 1f) * 100f).roundToInt().coerceIn(0, 100)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (report == null) {
                                "尚未生成对白忠实度报告"
                            } else {
                                "原著对白保留：${report.coveredDialogues}/${report.totalNovelDialogues} 句（$pct%）"
                            },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        if (effectiveNovelText.isNotBlank()) {
                            TextButton(
                                onClick = { showOriginalNovelPane = !showOriginalNovelPane },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = if (showOriginalNovelPane) "收起原文" else "查看原文对照",
                                    fontSize = 12.sp,
                                    color = HuangguoColors.MangoGold
                                )
                            }
                        }
                    }

                    if (showOriginalNovelPane && effectiveNovelText.isNotBlank()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 160.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.InsetSurface)
                                .padding(10.dp)
                        ) {
                            items(effectiveNovelText.lines()) { paragraph ->
                                Text(paragraph, color = HuangguoColors.TextSecondary, fontSize = 12.sp, lineHeight = 17.sp)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val filterItems: List<Pair<ComicFidelityIssueKind?, String>> = listOf(
                            null to "全部(${issues.size})",
                            ComicFidelityIssueKind.MISSING_DIALOGUE to "漏台词(${issues.count { it.kind == ComicFidelityIssueKind.MISSING_DIALOGUE }})",
                            ComicFidelityIssueKind.WRONG_SPEAKER to "错位(${issues.count { it.kind == ComicFidelityIssueKind.WRONG_SPEAKER }})",
                            ComicFidelityIssueKind.OUT_OF_ORDER to "倒置(${issues.count { it.kind == ComicFidelityIssueKind.OUT_OF_ORDER }})"
                        )
                        filterItems.forEach { (kind, label) ->
                            val active = selectedFilter == kind
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                    .clickable { selectedFilter = kind }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = label,
                                    color = if (active) Color.White else HuangguoColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (filteredIssues.isEmpty()) {
                        item {
                            val passed = report != null && issues.isEmpty()
                            val tint = if (passed) HuangguoColors.EmeraldDone else HuangguoColors.TextSecondary
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (passed) HuangguoColors.SuccessSoftBg else HuangguoColors.SurfaceCard)
                                    .padding(16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (passed) Icons.Rounded.CheckCircle else Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(28.dp)
                                )
                                Text(
                                    text = when {
                                        report == null -> "尚未校验，请点击下方按钮生成报告"
                                        issues.isNotEmpty() -> "当前筛选下没有问题"
                                        else -> "本次校验未发现对白问题"
                                    },
                                    color = tint,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    } else {
                        items(filteredIssues, key = { it.id }) { issue ->
                            val badgeBg = when (issue.kind) {
                                ComicFidelityIssueKind.MISSING_DIALOGUE -> HuangguoColors.ErrorSoftBg
                                ComicFidelityIssueKind.WRONG_SPEAKER -> HuangguoColors.WarningSoftBg
                                ComicFidelityIssueKind.OUT_OF_ORDER -> HuangguoColors.SandContainer
                            }
                            val badgeInk = when (issue.kind) {
                                ComicFidelityIssueKind.MISSING_DIALOGUE -> HuangguoColors.ErrorInk
                                ComicFidelityIssueKind.WRONG_SPEAKER -> HuangguoColors.MangoGold
                                ComicFidelityIssueKind.OUT_OF_ORDER -> HuangguoColors.TextSecondary
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(badgeBg)
                                            .padding(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = issue.kind.label,
                                            color = badgeInk,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                    if (issue.speaker.isNotBlank()) {
                                        Text(
                                            text = "原著说话人：${issue.speaker}" +
                                                if (issue.actualSpeaker.isNotBlank()) "（当前误作 ${issue.actualSpeaker}）" else "",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp
                                        )
                                    }
                                }

                                Text(
                                    text = "“${issue.dialogueText}”",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )

                                if (issue.sourceSnippet.isNotBlank()) {
                                    Text(
                                        text = "原著上下文：…${issue.sourceSnippet}…",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val targetId = issue.matchedPanelId
                                        ?: chapter.panels.getOrNull(issue.suggestedInsertAfterPanelIndex.coerceIn(0, chapter.panels.lastIndex.coerceAtLeast(0)))?.id
                                    if (targetId != null) {
                                        val jumpIdx = issue.matchedPanelIndex ?: issue.suggestedInsertAfterPanelIndex
                                        val jumpLabel = if (jumpIdx < 0) "定位开头" else "定位第 ${jumpIdx + 1} 格"
                                        TextButton(
                                            onClick = { onJumpToPanel(targetId) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                        ) {
                                            Text(jumpLabel, fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                                        }
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    val actionLabel = when (issue.kind) {
                                        ComicFidelityIssueKind.WRONG_SPEAKER -> "一键改说话人"
                                        ComicFidelityIssueKind.MISSING_DIALOGUE -> if (issue.suggestedInsertAfterPanelIndex < 0) "插在开头" else "插入第 ${issue.suggestedInsertAfterPanelIndex + 1} 格"
                                        ComicFidelityIssueKind.OUT_OF_ORDER -> "按顺位补入气泡"
                                    }
                                    OutlinedButton(
                                        enabled = !isBusy,
                                        onClick = { onFixIssue(issue) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        shape = RoundedCornerShape(999.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Edit,
                                            contentDescription = null,
                                            tint = HuangguoColors.MangoGold,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(" $actionLabel", fontSize = 11.5.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("关闭", color = HuangguoColors.TextSecondary)
                    }
                    Button(
                        enabled = !isBusy,
                        onClick = onRecheckFidelity,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                    ) {
                        Icon(imageVector = Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text(" 重新实时校验原著对白", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
            }
        }
    }
}
