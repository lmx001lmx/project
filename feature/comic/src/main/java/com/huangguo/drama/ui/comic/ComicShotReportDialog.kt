package com.huangguo.drama.ui.comic

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.data.*
import kotlinx.coroutines.launch

@Composable
internal fun ComicShotReportDialog(
    chapter: ComicChapter, report: ComicShotReport, rows: List<PanelComparison>, isBusy: Boolean,
    submit: suspend (ComicChapter, ComicShotReport, SyncRequest) -> Unit, onDismiss: () -> Unit
) {
    val form = remember { ComicFormSubmission() }
    val scope = rememberCoroutineScope()
    var choosing by remember(chapter.shotLinks) { mutableStateOf<String?>(null) }
    var pending by remember(rows, chapter.contentVersion, chapter.shotLinks, report) { mutableStateOf<SyncRequest?>(null) }
    val available = remember(report, chapter.shotLinks) { report.shots.filterNot { it.id in chapter.shotLinks.values } }
    val enabled = !isBusy && !form.busy
    fun run(request: SyncRequest) {
        if (enabled) scope.launch {
            form.submit("未同步", { submit(chapter, report, request) }) { choosing = null; pending = null }
        }
    }
    RepairDialogFrame(onDismissRequest = { if (!form.busy) onDismiss() }, title = { Text("剧本 ↔ 漫画 · 分镜差异") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            form.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val request = pending
            val panelId = choosing
            when {
                request != null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    val row = rows.single { it.panel.id == request.panelId }
                    val diff = row.differences.single { it.field == request.field }
                    val toRoom = request.direction == SyncDirection.TO_ROOM
                    Text("第 ${row.panel.panelIndex + 1} 格 · 用${if (toRoom) "漫画覆盖剧本" else "剧本覆盖漫画"}的${diff.field.label}？")
                    Text("剧本：${diff.room.ifEmpty { "（空）" }}\n漫画：${diff.comic.ifEmpty { "（空）" }}")
                    Text(if (diff.field == SyncField.CAST) "角色变化会使目标画面需要重新生成。不会自动生图。"
                        else "按换行匹配同类气泡，多余气泡会删除。保留底图和拟声词。")
                    TextButton(enabled = enabled, onClick = { run(request) }) { Text("确认覆盖此字段") }
                    TextButton(enabled = enabled, onClick = { pending = null }) { Text("返回差异") }
                }
                panelId != null -> {
                    TextButton(onClick = { choosing = null }, enabled = enabled) { Text("返回 · 选择未关联分镜") }
                    LazyColumn {
                        items(available, key = { it.id }) { shot ->
                            TextButton(enabled = enabled, onClick = { run(SyncRequest(panelId, shot.id, SyncDirection.BIND)) }) {
                                Text("镜 ${shot.shotIndex} · ${shot.dialogue.ifBlank { shot.visualPrompt }}", maxLines = 4)
                            }
                        }
                    }
                }
                else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Text(report.error.ifBlank { if (report.shots.isEmpty()) "本章暂无剧本分镜" else "${rows.count { it.affected }} 格有差异 · ${available.size} 镜未关联。按顺序建议，确认关联后按 ID 跟踪。" })
                    }
                    items(rows.sortedByDescending { it.affected }, key = { it.panel.id }) { row ->
                        val id = row.panel.id
                        val shot = row.shot
                        Text("第 ${row.panel.panelIndex + 1} 格 · " + when {
                            shot == null -> "未匹配"
                            row.linked -> "已关联镜 ${shot.shotIndex}"
                            else -> "建议镜 ${shot.shotIndex}"
                        }, fontWeight = FontWeight.Bold)
                        if (row.warning.isNotEmpty()) Text(row.warning)
                        if (shot != null) Text("镜：${shot.visualPrompt}\n格：${row.panel.visualPrompt}", maxLines = 5)
                        Row {
                            if (row.linked) TextButton(enabled = enabled, onClick = {
                                run(SyncRequest(id, shot?.id, SyncDirection.UNBIND))
                            }) { Text("解除关联") }
                            else {
                                if (shot != null) TextButton(enabled = enabled, onClick = {
                                    run(SyncRequest(id, shot.id, SyncDirection.BIND))
                                }) { Text("确认关联") }
                                if (available.isNotEmpty()) TextButton(enabled = enabled, onClick = { choosing = id }) { Text("手动选镜") }
                            }
                        }
                        if (shot != null && !row.affected) Text("台词、旁白与角色一致")
                        row.differences.forEach { diff ->
                            Text("${diff.field.label} · 剧本：${diff.room.ifEmpty { "（空）" }}\n漫画：${diff.comic.ifEmpty { "（空）" }}")
                            if (row.linked && shot != null) Row {
                                for (direction in listOf(SyncDirection.TO_COMIC, SyncDirection.TO_ROOM)) {
                                    TextButton(enabled = enabled, onClick = { pending = SyncRequest(id, shot.id, direction, diff.field) }) {
                                        Text(if (direction == SyncDirection.TO_COMIC) "写入漫画" else "写回剧本")
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }
    }, confirmButton = { TextButton(enabled = !form.busy, onClick = onDismiss) { Text("关闭") } })
}
