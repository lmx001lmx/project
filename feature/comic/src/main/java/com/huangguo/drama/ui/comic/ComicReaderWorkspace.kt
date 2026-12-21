package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

@Composable
internal fun RepairMarkButton(marked: Boolean, onClick: () -> Unit) {
    ReaderActionPill(if (marked) "待修" else "标记待修", enabled = true, filled = marked, onClick = onClick)
}

@Composable
internal fun RepairDialogFrame(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit = {}
) {
    Dialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.imePadding().padding(16.dp).widthIn(max = 480.dp).fillMaxWidth(),
            shape = RoundedCornerShape(22.dp), color = HuangguoColors.SurfaceCard,
            contentColor = HuangguoColors.TextPrimary
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                androidx.compose.material3.ProvideTextStyle(androidx.compose.material3.MaterialTheme.typography.titleLarge, title)
                Box(Modifier.fillMaxWidth().weight(1f, fill = false)) { text() }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    dismissButton()
                    confirmButton()
                }
            }
        }
    }
}

@Composable
internal fun ComicRepairList(chapter: ComicChapter, onSelect: (ComicPanel) -> Unit, onDismiss: () -> Unit) {
    val marked = chapter.panels.filter { it.id in chapter.repairNotes }.sortedBy { it.panelIndex }
    RepairDialogFrame(
        onDismissRequest = onDismiss,
        title = { Text("本话待修清单 · ${marked.size}") },
        text = {
            if (marked.isEmpty()) Text("还没有待修分格。阅读时点「标记待修」即可添加。")
            else LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(marked, key = { it.id }) { panel ->
                    StoryboardEntry(panel, chapter.repairNotes.getValue(panel.id), false) { onSelect(panel) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

@Composable
internal fun ComicRepairDialog(
    chapter: ComicChapter,
    panel: ComicPanel,
    isBusy: Boolean,
    save: suspend (ComicChapter, String, String?) -> Unit,
    onInpaint: () -> Unit,
    onRedraw: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val form = remember(panel.id) { ComicFormSubmission() }
    // Keep the version the reader actually saw, even if a new image arrives mid-edit.
    var baseline by remember(panel.id) { mutableStateOf(chapter) }
    val existing = baseline.repairNotes[panel.id]
    var note by remember(panel.id) { mutableStateOf(existing.orEmpty()) }
    LaunchedEffect(panel.id) {
        if (existing == null) form.submit("标记失败", { save(baseline, panel.id, "") }) {
            baseline = baseline.copy(repairNotes = baseline.repairNotes + (panel.id to ""))
        }
    }
    fun submit(value: String?, next: () -> Unit) {
        if (form.busy) return
        if (value == existing) next() else scope.launch {
            form.submit("批注保存失败", { save(baseline, panel.id, value) }) { next() }
        }
    }
    RepairDialogFrame(
        onDismissRequest = {
            if (form.error != null) onDismiss() else if (!form.busy) submit(note, onDismiss)
        },
        title = { Text("第 ${panel.panelIndex + 1} 格 · 待修") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(note, { note = it.take(500) }, Modifier.fillMaxWidth(),
                    enabled = !form.busy, label = { Text("瑕疵批注（可选）") },
                    placeholder = { Text("例如：左手多了一根手指") }, maxLines = 4)
                Text("打开精修不会立即生图。修好并复核后，点「已解决」移出清单。", fontSize = 12.sp)
                Row {
                    TextButton(enabled = !form.busy && !isBusy && panel.imagePath.isNotBlank() && !panel.isPlaceholder,
                        onClick = { submit(note, onInpaint) }) { Text("局部重绘") }
                    TextButton(enabled = !form.busy && !isBusy,
                        onClick = { submit(note, onRedraw) }) { Text("单格重绘") }
                }
                form.error?.let { Text(it, color = HuangguoColors.ErrorInk) }
            }
        },
        confirmButton = { TextButton(enabled = !form.busy, onClick = { submit(note, onDismiss) }) { Text("保存批注") } },
        dismissButton = {
            TextButton(enabled = !form.busy, onClick = { submit(null, onDismiss) }) {
                Text(if (existing == null) "取消" else "已解决")
            }
        }
    )
}

/** Measure the available pane, not the device type: folding and split-screen resize it at runtime. */
@Composable
internal fun ComicReaderWorkspace(
    panels: List<ComicPanel>,
    repairNotes: Map<String, String>,
    selectedId: String?,
    onSelect: (ComicPanel) -> Unit,
    content: @Composable (Boolean) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 760.dp && panels.isNotEmpty()
        val railWidth = (maxWidth * 0.34f).coerceIn(248.dp, 380.dp)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (wide) {
                val state = rememberLazyListState()
                LaunchedEffect(selectedId, panels) {
                    val index = panels.indexOfFirst { it.id == selectedId }
                    if (index >= 0 && state.layoutInfo.visibleItemsInfo.none { it.index == index }) state.scrollToItem(index)
                }
                Column(Modifier.width(railWidth).fillMaxHeight().background(HuangguoColors.InsetSurface).padding(12.dp)) {
                    Text("分镜列表 · ${panels.size} 格", fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
                    Text("选择分格微调气泡", fontSize = 12.sp, color = HuangguoColors.TextMuted,
                        modifier = Modifier.padding(bottom = 10.dp))
                    LazyColumn(state = state, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(panels, key = { it.id }) { panel ->
                            StoryboardEntry(panel, repairNotes[panel.id], panel.id == selectedId) { onSelect(panel) }
                        }
                    }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content(wide) }
        }
    }
}

@Composable
private fun StoryboardEntry(panel: ComicPanel, note: String?, selected: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
        .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
        .clickable(onClick = onClick).padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("第 ${panel.panelIndex + 1} 格 · ${panel.bubbles.size} 气泡", Modifier.weight(1f),
                fontSize = 12.sp, fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
            if (note != null) Text("待修", color = HuangguoColors.MangoGold, fontSize = 12.sp)
        }
        Text(note?.takeIf(String::isNotBlank) ?: panel.visualPrompt.ifBlank { panel.sceneName },
            maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = HuangguoColors.TextSecondary)
    }
}
