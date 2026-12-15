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
    if (onImportEditableBundle != null || onBackupEditableBundle != null) {
        Column {
            Row {
                if (onImportEditableBundle != null) {
                    TextButton(onClick = onImportEditableBundle) { Text("导入漫画工程包") }
                }
                if (onBackupEditableBundle != null) {
                    TextButton(onClick = onBackupEditableBundle) { Text("备份漫画工程包") }
                }
            }
            Text(".hgcomic.zip 备份已保存的制作偏好、视觉设定及全部稿件（含原文），不含本页未提交的修改。导入保留已有设置，同话次另存为分支，不会启动任务。",
                fontSize = 12.sp, color = HuangguoColors.TextSecondary)
        }
    }
    if (trash.isNotEmpty()) {
        var expanded by remember { mutableStateOf(false) }
        Column {
            TextButton(onClick = { expanded = !expanded }) { Text("回收站 · ${trash.size} 批可恢复") }
            if (expanded) trash.forEach { batch ->
                TextButton(onClick = { onRestoreBatch(batch.batchId) }) {
                    val date = java.text.DateFormat.getDateTimeInstance().format(java.util.Date(batch.createdAtMs))
                    Text("恢复 $date 删除的 ${batch.chapterIds.size} 话")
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
                    val originalCap = batch.metadata.maxBudgetCny
                    var capInput by remember(batch.manifestFile, originalCap) { mutableStateOf("") }
                    val cap = if (capInput.isBlank()) originalCap else capInput.toDoubleOrNull()
                        ?.takeIf { it.isFinite() && it > originalCap }
                    if (originalCap > 0.0) {
                        OutlinedTextField(
                            value = capInput, onValueChange = { capInput = it.trim() },
                            label = { Text("累计预算上限 ¥$originalCap，可填写更高总额") },
                            isError = cap == null, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (onResumeIncompleteBatch != null) {
                            TextButton(
                                enabled = cap != null,
                                onClick = { onResumeIncompleteBatch(batch.copy(metadata = batch.metadata.copy(maxBudgetCny = requireNotNull(cap))), false) },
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
                                enabled = cap != null,
                                onClick = { onResumeIncompleteBatch(batch.copy(metadata = batch.metadata.copy(maxBudgetCny = requireNotNull(cap))), true) },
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
                                onClick = { onDiscardIncompleteBatch(batch) },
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
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionHeading(
            step = "1",
            title = "剧情来源",
            hint = if (sourceMode == ComicSourceMode.EXISTING_CHAPTERS) {
                "已选 ${sortedSelectedChapters.size}/${chapterOptions.size} 章"
            } else {
                "支持直接粘贴小说段落"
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
            if (chapterOptions.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "点击章节可单选或多选批量生成",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                    val allSelected = selectedChapters.size == chapterOptions.size
                    Text(
                        text = if (allSelected) "仅选首章" else "全选全部",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable {
                                onSelectedChaptersChange(if (allSelected) {
                                    setOf(chapterOptions.first())
                                } else {
                                    chapterOptions.toSet()
                                })
                            }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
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
                                    if (selectedChapters.size > 1) {
                                        selectedChapters - chapterNum
                                    } else {
                                        selectedChapters
                                    }
                                } else {
                                    selectedChapters + chapterNum
                                })
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (selected && selectedChapters.size > 1) {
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
                placeholder = {
                    Text(
                        text = "自定义标题（选填，例如：雨夜决战）",
                        fontSize = 13.sp
                    )
                }
            )
            OutlinedTextField(
                value = customText,
                onValueChange = { onCustomTextChange(it) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
                maxLines = 7,
                shape = RoundedCornerShape(14.dp),
                colors = textFieldColors,
                placeholder = {
                    Text(
                        text = "在此粘贴小说正文、场景片段或对话脚本...",
                        fontSize = 13.sp
                    )
                }
            )
        }
    }
}
