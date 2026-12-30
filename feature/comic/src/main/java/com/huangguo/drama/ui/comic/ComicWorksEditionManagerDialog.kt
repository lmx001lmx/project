package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.ui.theme.HuangguoColors

@Composable
internal fun EditionManagerDialog(
    isBusy: Boolean,
    groups: List<List<ComicChapter>>,
    onBranch: (ComicChapter) -> Unit,
    onDismiss: () -> Unit,
    onSetPrimary: (ComicChapter) -> Unit,
    onUpdateLabel: (ComicChapter, String) -> Unit,
    onNormalizePrimaryEditions: () -> Unit
) {
    var editingChapter by remember { mutableStateOf<ComicChapter?>(null) }
    var comparison by remember(groups) { mutableStateOf<Pair<ComicChapter, ComicChapter>?>(null) }
    var labelText by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("多版本主稿管理", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "同一章节槽位的多个版本必须且只能有一个主稿；主稿用于阅读排序、装订与默认导出。",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp
                )
                if (groups.isEmpty()) {
                    Text("暂无漫画话次", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                }
                groups.forEach { group ->
                    val first = group.firstOrNull() ?: return@forEach
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(HuangguoColors.InsetSurface)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "第 ${first.parentChapterNumber ?: first.chapterNumber} 话" +
                                (first.subEpisodeIndex?.let { " · 子话 $it" } ?: "") +
                                " · ${group.size} 个版本",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val reference = group.firstOrNull { it.isPrimaryEdition } ?: first
                        group.forEach { chapter ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        if (chapter.isPrimaryEdition) {
                                            Icon(Icons.Rounded.Star, contentDescription = "主版本", tint = HuangguoColors.MangoGold, modifier = Modifier.size(13.dp))
                                        }
                                        Text(
                                            text = chapter.title.ifBlank { chapter.id },
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 12.sp,
                                            fontWeight = if (chapter.isPrimaryEdition) FontWeight.Bold else FontWeight.Normal,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = if (chapter.editionLabel.isNotBlank()) "版本名：${chapter.editionLabel}" else "未命名版本",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 10.5.sp
                                    )
                                }
                                if (!chapter.isPrimaryEdition) {
                                    TextButton(
                                        enabled = !isBusy,
                                        onClick = { onSetPrimary(chapter) },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                    ) {
                                        Text("设为主稿", color = HuangguoColors.MangoGold, fontSize = 11.sp)
                                    }
                                } else {
                                    Text("当前主稿", color = HuangguoColors.MangoGold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                                TextButton(
                                    enabled = !isBusy,
                                    onClick = {
                                        editingChapter = chapter
                                        labelText = chapter.editionLabel
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("改名", color = HuangguoColors.TextPrimary, fontSize = 11.sp)
                                }
                            }
                            Row {
                                TextButton(enabled = !isBusy, onClick = { onBranch(chapter) }) { Text("复制为分支") }
                                if (chapter.id != reference.id) {
                                    TextButton(onClick = { comparison = reference to chapter }) {
                                        Text(if (reference.isPrimaryEdition) "与主稿对比" else "与首稿对比")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !isBusy, onClick = onNormalizePrimaryEditions) {
                Text("整理唯一主稿", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = HuangguoColors.TextSecondary)
            }
        }
    )

    comparison?.let { (left, right) ->
        val versions = listOf(left, right)
        val ordered = remember(left, right) { versions.map { edition -> edition.panels.sortedBy { it.panelIndex } } }
        AlertDialog(
            onDismissRequest = { comparison = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("逐格对比", color = HuangguoColors.TextPrimary) },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            versions.forEach { edition ->
                                Text(edition.editionLabel.ifBlank { if (edition.isPrimaryEdition) "主稿" else edition.title },
                                    modifier = Modifier.weight(1f), color = HuangguoColors.MangoGold)
                            }
                        }
                    }
                    items(ordered.maxOf { it.size }) { index ->
                        Text("第 ${index + 1} 格", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ordered.forEach { panels ->
                                val panel = panels.getOrNull(index)
                                Column(Modifier.weight(1f)) {
                                    if (panel == null) Text("此版本无此格") else {
                                        if (panel.imagePath.isNotBlank()) {
                                            ComicAsyncImage(panel.imagePath, "第 ${index + 1} 格", contentScale = ContentScale.Fit,
                                                modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp))
                                        }
                                        Text(panel.visualPrompt, fontSize = 11.sp, color = HuangguoColors.TextSecondary)
                                        panel.bubbles.forEach { Text(it.text, fontSize = 12.sp, color = HuangguoColors.TextPrimary) }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { comparison = null }) { Text("关闭对比") } }
        )
    }

    editingChapter?.let { target ->
        AlertDialog(
            onDismissRequest = { editingChapter = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("修改版本名称", color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = labelText,
                    onValueChange = { labelText = it.take(40) },
                    label = { Text("版本名（如原版 / 重制版 / 导演剪辑版）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = HuangguoColors.MangoGold,
                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                    )
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        editingChapter = null
                        onUpdateLabel(target, labelText.trim())
                    }
                ) {
                    Text("保存", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { editingChapter = null }) {
                    Text("取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}
