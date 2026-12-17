package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.UUID
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ComicPublicationDialog(
    chapter: ComicChapter,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String, Boolean) -> Unit
) {
    var author by remember(chapter.id) { mutableStateOf(chapter.authorName) }
    var cover by remember(chapter.id) { mutableStateOf(chapter.includeCoverPage) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("封面与署名") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = author, onValueChange = { author = it },
                    label = { Text("作者署名（可留空）") }, singleLine = true, isError = author.trim().length > 100)
                Row {
                    Text("导出时添加封面扉页", modifier = Modifier.weight(1f))
                    Switch(checked = cover, onCheckedChange = { cover = it })
                }
                Text("署名显示在封面和页面页脚。保存后重新导出即可生效，无需重新生图。")
            }
        },
        confirmButton = {
            TextButton(enabled = !isBusy && author.trim().length <= 100,
                onClick = { onConfirm(author.trim(), cover) }) { Text("保存设置") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun ComicInsertPanelDialog(
    chapter: ComicChapter,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    initialIndex: Int = chapter.panels.size,
    onConfirm: (ComicPanel, Int) -> Unit
) {
    var prompt by remember(chapter.id) { mutableStateOf("") }
    var characters by remember(chapter.id) { mutableStateOf("") }
    var scene by remember(chapter.id) { mutableStateOf("") }
    var position by remember(chapter.id, initialIndex) { mutableStateOf((initialIndex + 1).toString()) }
    val index = position.toIntOrNull()?.minus(1)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        title = { Text("插入新分格") },
        text = {
            Column(modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = position, onValueChange = { position = it }, singleLine = true,
                    label = { Text("插入为第几格（1–${chapter.panels.size + 1}）") },
                    isError = index == null || index !in 0..chapter.panels.size)
                OutlinedTextField(value = prompt, onValueChange = { prompt = it }, minLines = 3,
                    label = { Text("画面描述（不含对白文字）") })
                OutlinedTextField(value = characters, onValueChange = { characters = it },
                    label = { Text("出场角色（逗号分隔）") })
                OutlinedTextField(value = scene, onValueChange = { scene = it }, label = { Text("场景名称") })
                Text("先创建待绘制分格，自动调整分页。随后可编辑气泡、选择画幅并单独生成图片；创建分格不收费。")
            }
        },
        confirmButton = {
            TextButton(enabled = !isBusy && prompt.isNotBlank() && index != null && index in 0..chapter.panels.size,
                onClick = {
                    val insert = requireNotNull(index)
                    onConfirm(ComicPanel(id = "panel_${UUID.randomUUID()}", panelIndex = insert,
                        aspect = chapter.panels.sortedBy { it.panelIndex }.let { ordered ->
                            ordered.getOrNull(insert - 1)?.aspect ?: ordered.firstOrNull()?.aspect
                                ?: ComicPanelAspect.PORTRAIT_3_4
                        },
                        visualPrompt = prompt.trim(), sceneName = scene.trim(),
                        characterNames = characters.split(",", "，").map(String::trim).filter(String::isNotEmpty).distinct()), insert)
                }) { Text("创建分格") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
fun ComicOmnibusDialog(
    chapters: List<ComicChapterSummary>,
    isBusy: Boolean,
    initialTitle: String = "漫画合集",
    onDismiss: () -> Unit,
    onConfirm: (List<String>, String, Boolean, Boolean, Boolean) -> Unit
) {
    // IDs distinguish alternate versions of the same chapter number.
    var ordered by remember(chapters) { mutableStateOf(chapters) }
    val editions = remember(chapters) {
        chapters.groupBy { (it.parentChapterNumber ?: it.chapterNumber) to it.subEpisodeIndex }.values.flatMap { versions ->
            versions.mapIndexed { index, chapter -> chapter.id to index + 1 }
        }.toMap()
    }
    var selected by remember(chapters) { mutableStateOf(emptySet<String>()) }
    var title by remember(initialTitle) { mutableStateOf(initialTitle.trim().ifBlank { "漫画合集" }.take(100)) }
    var pdf by remember { mutableStateOf(true) }
    var cbz by remember { mutableStateOf(false) }
    var includeCoverAndToc by remember { mutableStateOf(true) }
    fun move(index: Int, offset: Int) {
        val destination = index + offset
        if (destination in ordered.indices) ordered = ordered.toMutableList().apply { add(destination, removeAt(index)) }
    }
    StudioBottomSheet(onDismiss = { if (!isBusy) onDismiss() }) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 690.dp)
                .imePadding(),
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
                    Text(
                        text = "导出多话合集",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(enabled = !isBusy, onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = HuangguoColors.TextSecondary)
                    }
                }
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        enabled = !isBusy,
                        singleLine = true,
                        label = { Text("合集书名") },
                        isError = title.trim().length > 100,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("勾选要收录的话次，可用上移、下移调整装订顺序。各话须完成出图且阅读方向一致。")
                    ordered.forEachIndexed { index, chapter ->
                        Column {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = chapter.id in selected,
                                    enabled = !isBusy && chapter.panelCount > 0 && chapter.readyPanelCount == chapter.panelCount,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) selected + chapter.id else selected - chapter.id
                                    }
                                )
                                Text(
                                    "第 ${chapter.chapterNumber} 话 · ${chapter.title}\n${chapter.readyPanelCount}/${chapter.panelCount} 格就绪 · 版本 ${editions[chapter.id]}\n" +
                                        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(chapter.updatedAtMs)),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row {
                                TextButton(enabled = !isBusy && index > 0, onClick = { move(index, -1) }) { Text("上移") }
                                TextButton(enabled = !isBusy && index < ordered.lastIndex, onClick = { move(index, 1) }) { Text("下移") }
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("PDF", Modifier.weight(1f))
                        Switch(checked = pdf, enabled = !isBusy, onCheckedChange = { pdf = it })
                        Text("CBZ", Modifier.weight(1f))
                        Switch(checked = cbz, enabled = !isBusy, onCheckedChange = { cbz = it })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("附带单行本封面与目录页", Modifier.weight(1f))
                        Switch(checked = includeCoverAndToc, enabled = !isBusy, onCheckedChange = { includeCoverAndToc = it })
                    }
                    Text("只执行本地排版和打包，不会调用生图模型。")
                }
                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(enabled = !isBusy, onClick = onDismiss) {
                        Text("取消", color = HuangguoColors.TextSecondary)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    TextButton(
                        enabled = !isBusy && selected.isNotEmpty() && title.isNotBlank() && title.trim().length <= 100 && (pdf || cbz),
                        onClick = { onConfirm(ordered.filter { it.id in selected }.map { it.id }, title.trim(), pdf, cbz, includeCoverAndToc) }
                    ) {
                        Text("导出 ${selected.size} 话")
                    }
                }
            }
        }
    }
}
