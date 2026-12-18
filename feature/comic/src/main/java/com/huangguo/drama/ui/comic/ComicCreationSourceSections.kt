package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import com.huangguo.drama.comic.ComicIncompleteBatch
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.ui.components.CompactAdvancedToggleRow
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun ComicCreationRecoverySection(
    onImportEditableBundle: (() -> Unit)?,
    onBackupEditableBundle: (() -> Unit)?,
    trash: List<ComicTrashBatchInfo>,
    onRestoreBatch: (String) -> Unit,
    incompleteBatches: List<ComicIncompleteBatch>,
    onResumeIncompleteBatch: ((ComicIncompleteBatch, Boolean) -> Unit)?,
    onDiscardIncompleteBatch: ((ComicIncompleteBatch) -> Unit)?
) {
    val hasBundleTools = onImportEditableBundle != null || onBackupEditableBundle != null
    var pendingDiscard by remember { mutableStateOf<ComicIncompleteBatch?>(null) }
    if (hasBundleTools || trash.isNotEmpty()) {
        var toolsExpanded by remember { mutableStateOf(false) }
        var trashExpanded by remember { mutableStateOf(false) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactAdvancedToggleRow(
                label = "工程包与回收站",
                expanded = toolsExpanded,
                onToggle = { toolsExpanded = !toolsExpanded },
                badgeText = if (trash.isNotEmpty()) "回收站 ${trash.size} 批" else null
            )
            if (toolsExpanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (hasBundleTools) {
                        Row {
                            if (onImportEditableBundle != null) {
                                TextButton(onClick = onImportEditableBundle) { Text("导入漫画工程包") }
                            }
                            if (onBackupEditableBundle != null) {
                                TextButton(onClick = onBackupEditableBundle) { Text("备份漫画工程包") }
                            }
                        }
                        Text(
                            text = ".hgcomic.zip 备份已保存的制作偏好、视觉设定及全部稿件（含原文），不含本页未提交的修改。导入保留已有设置，同话次另存为分支，不会启动任务。",
                            fontSize = 11.5.sp,
                            lineHeight = 15.5.sp,
                            color = HuangguoColors.TextSecondary
                        )
                    }
                    if (trash.isNotEmpty()) {
                        TextButton(onClick = { trashExpanded = !trashExpanded }) {
                            Text(
                                if (trashExpanded) "收起回收站（${trash.size} 批可恢复）"
                                else "回收站 · ${trash.size} 批可恢复"
                            )
                        }
                        if (trashExpanded) {
                            trash.forEach { batch ->
                                TextButton(onClick = { onRestoreBatch(batch.batchId) }) {
                                    val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(batch.createdAtMs))
                                    Text("恢复 $date 删除的 ${batch.chapterIds.size} 话")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (incompleteBatches.isNotEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(HuangguoColors.WarningSoftBg)
                .border(1.dp, HuangguoColors.DecisionStroke, RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "发现 ${incompleteBatches.size} 个未完成漫画任务断点",
                color = HuangguoColors.WarningInk,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            incompleteBatches.forEach { batch ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${batch.metadata.artStyle.label} · ${batch.metadata.format.label}（已完成 ${batch.completedChapters}/${batch.totalChapters} 话）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    val firstCh = batch.metadata.chapters.firstOrNull()?.chapterNumber ?: 1
                    val lastCh = batch.metadata.chapters.lastOrNull()?.chapterNumber ?: firstCh
                    Text(
                        text = "范围：第 $firstCh – $lastCh 话",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onResumeIncompleteBatch != null) {
                            TextButton(
                                onClick = { onResumeIncompleteBatch(batch, false) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "前台续作",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            TextButton(
                                onClick = { onResumeIncompleteBatch(batch, true) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "后台续跑",
                                    color = HuangguoColors.SkyProcessing,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (onDiscardIncompleteBatch != null) {
                            TextButton(
                                onClick = { pendingDiscard = batch },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "放弃断点",
                                    color = HuangguoColors.CrimsonHot,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    pendingDiscard?.let { batch ->
        AlertDialog(
            onDismissRequest = { pendingDiscard = null },
            title = { Text("放弃该断点？") },
            text = {
                Text(
                    "该任务已完成 ${batch.completedChapters}/${batch.totalChapters} 话，放弃后进度不可恢复，需要重新创建任务。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDiscard = null
                        onDiscardIncompleteBatch?.invoke(batch)
                    }
                ) {
                    Text("确认放弃", color = HuangguoColors.CrimsonHot, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDiscard = null }) {
                    Text("保留断点", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

internal enum class ComicSourceMode(val label: String) {
    EXISTING_CHAPTERS("已有章节"),
    CUSTOM_STORY("粘贴自定义剧情")
}

@Composable
internal fun ComicCreationSourceSection(
    sourceMode: ComicSourceMode,
    onSourceModeChange: (ComicSourceMode) -> Unit,
    chapterOptions: List<Int>,
    selectedChapters: Set<Int>,
    onSelectedChaptersChange: (Set<Int>) -> Unit,
    sortedSelectedChapters: List<Int>,
    customTitle: String,
    onCustomTitleChange: (String) -> Unit,
    customText: String,
    onCustomTextChange: (String) -> Unit
) {
    val allChaptersSelected = chapterOptions.isNotEmpty() && chapterOptions.all { it in selectedChapters }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(
            step = "1",
            title = "剧情来源",
            hint = if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                if (sortedSelectedChapters.isEmpty()) "请选择章节" else "可多选批量生成"
            } else {
                "粘贴或输入剧情，正文必填"
            }
        )

        // 分段胶囊切换条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(HuangguoColors.SandContainer)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ComicSourceMode.entries.filter { it != ComicSourceMode.EXISTING_CHAPTERS || chapterOptions.isNotEmpty() }.forEach { mode ->
                val active = sourceMode == mode
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(11.dp))
                        .background(if (active) HuangguoColors.SurfaceCard else Color.Transparent)
                        .border(
                            width = if (active) 1.dp else 0.dp,
                            color = if (active) HuangguoColors.MangoGold else Color.Transparent,
                            shape = RoundedCornerShape(11.dp)
                        )
                        .clickable { onSourceModeChange(mode) }
                        .padding(vertical = 8.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                        fontSize = 12.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
            if (chapterOptions.isEmpty()) {
                Text(
                    text = "暂无可选章节，请切换到「粘贴自定义剧情」直接输入剧情。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (sortedSelectedChapters.isEmpty()) "尚未选择章节" else "已选 ${sortedSelectedChapters.size}/${chapterOptions.size} 章",
                            color = if (sortedSelectedChapters.isEmpty()) HuangguoColors.WarningInk else HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (sortedSelectedChapters.isEmpty()) {
                                "点选下方章节，可多选批量生成"
                            } else {
                                formatChapterSelection(sortedSelectedChapters)
                            },
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (chapterOptions.size > 1) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            QuickActionChip(
                                label = if (allChaptersSelected) "已全选" else "全选",
                                enabled = !allChaptersSelected,
                                onClick = { onSelectedChaptersChange(chapterOptions.toSet()) }
                            )
                            QuickActionChip(
                                label = "清空",
                                enabled = sortedSelectedChapters.isNotEmpty(),
                                onClick = { onSelectedChaptersChange(emptySet()) }
                            )
                        }
                    }
                }
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(chapterOptions, key = { it }) { chapterNum ->
                    val selected = chapterNum in selectedChapters
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                            .border(
                                width = 1.dp,
                                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                shape = RoundedCornerShape(999.dp)
                            )
                            .clickable {
                                onSelectedChaptersChange(if (selected) {
                                    selectedChapters - chapterNum
                                } else {
                                    selectedChapters + chapterNum
                                })
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = "第 $chapterNum 章",
                            color = if (selected) Color.White else HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        } else {
            val textFieldColors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = HuangguoColors.MangoGold,
                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                focusedContainerColor = HuangguoColors.SurfaceCard,
                unfocusedContainerColor = HuangguoColors.SurfaceCard,
                focusedTextColor = HuangguoColors.TextPrimary,
                unfocusedTextColor = HuangguoColors.TextPrimary,
                cursorColor = HuangguoColors.MangoGold,
                focusedLabelColor = HuangguoColors.MangoGold,
                unfocusedLabelColor = HuangguoColors.TextMuted,
                focusedPlaceholderColor = HuangguoColors.TextMuted,
                unfocusedPlaceholderColor = HuangguoColors.TextMuted
            )
            OutlinedTextField(
                value = customTitle,
                onValueChange = { onCustomTitleChange(it) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = textFieldColors,
                label = {
                    Text(
                        text = "标题（选填）",
                        fontSize = 12.5.sp
                    )
                },
                placeholder = {
                    Text(
                        text = "例如：雨夜决战",
                        fontSize = 13.sp
                    )
                }
            )
            OutlinedTextField(
                value = customText,
                onValueChange = { onCustomTextChange(it) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 5,
                maxLines = 8,
                shape = RoundedCornerShape(14.dp),
                colors = textFieldColors,
                label = {
                    Text(
                        text = "剧情正文（必填）",
                        fontSize = 12.5.sp
                    )
                },
                placeholder = {
                    Text(
                        text = "直接粘贴小说正文、场景片段或对话脚本，也可手动输入。\n例如：雨夜，旧码头。林夏握紧火把，听见身后传来脚步声……",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "提示：写明人物、场景与冲突，分镜会更准确；建议 200 字以上。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "已输入 ${customText.trim().length} 字",
                    color = if (customText.isBlank()) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun formatChapterSelection(chapters: List<Int>): String {
    if (chapters.isEmpty()) return ""
    val contiguous = chapters.zipWithNext().all { (a, b) -> b == a + 1 }
    return when {
        chapters.size == 1 -> "第 ${chapters.first()} 章"
        contiguous -> "第 ${chapters.first()}–${chapters.last()} 章"
        chapters.size <= 4 -> "第 ${chapters.joinToString("、")} 章"
        else -> "第 ${chapters.take(3).joinToString("、")} 等章"
    }
}

@Composable
private fun QuickActionChip(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (enabled) HuangguoColors.SurfaceCard else HuangguoColors.SandContainer)
            .border(
                width = 1.dp,
                color = if (enabled) HuangguoColors.BorderSubtle else Color.Transparent,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (enabled) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
