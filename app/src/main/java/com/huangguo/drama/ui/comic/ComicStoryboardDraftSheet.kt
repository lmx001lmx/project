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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicSourceMap
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

/**
 * 预审查分镜草稿工作台（Stage 1 Feature 01）：
 * 允许用户在批量出图前逐格审核与调整画面描述、景别、画幅、拆分或合并分格，
 * 支持按勾选分格精准局部渲染或先单格试画，并在底部实时估算渲染预算。
 */
@Composable
fun ComicStoryboardDraftSheet(
    chapter: ComicChapter,
    estimatedCostPerPanelCny: Double,
    onDismiss: () -> Unit,
    onSavePanelDraft: suspend (expected: ComicPanel, draft: ComicPanel) -> Result<Unit>,
    onRenderSelectedPanels: (panelIds: Set<String>) -> Unit,
    onTestRenderSinglePanel: (panelId: String) -> Unit,
    onSplitPanel: (panelId: String) -> Unit,
    onMergeWithNextPanel: (firstPanelId: String, secondPanelId: String) -> Unit,
    onMovePanelUp: (panelId: String) -> Unit,
    onMovePanelDown: (panelId: String) -> Unit,
    latestSource: String = "",
    onRevisePanelSource: (ComicChapter, String, String) -> Unit = { _, _, _ -> }
) {
    val orderedPanels = remember(chapter.panels) { chapter.panels.sortedBy { it.panelIndex } }
    val selectedIds = remember(chapter.id, orderedPanels.map { Triple(it.id, it.status, it.needsRedraw) }) {
        mutableStateMapOf<String, Boolean>().apply {
            orderedPanels.forEach { panel ->
                val defaultSelect = panel.status != ComicPanelStatus.READY || panel.needsRedraw
                put(panel.id, defaultSelect)
            }
        }
    }
    var editingPanel by remember(chapter.id, chapter.createdAtMs) { mutableStateOf<ComicPanel?>(null) }
    var saveError by remember(editingPanel) { mutableStateOf<String?>(null) }
    var promptDraft by remember { mutableStateOf("") }
    var aspectDraft by remember { mutableStateOf(ComicPanelAspect.WIDE_16_9) }
    var cameraDraft by remember { mutableStateOf("") }
    var savingInline by remember { mutableStateOf(false) }
    fun startEditing(panel: ComicPanel) {
        editingPanel = panel
        promptDraft = panel.visualPrompt
        aspectDraft = panel.aspect
        cameraDraft = panel.cameraAngle
    }
    var sourcePanel by remember(chapter.id, chapter.createdAtMs, chapter.contentVersion) { mutableStateOf<ComicPanel?>(null) }
    sourcePanel?.let { target ->
        val range = requireNotNull(target.sourceRange)
        val original = range.excerpt(chapter.sourceNovelText)
        val suggestion = remember(original, latestSource, range) {
            ComicSourceMap.revisedExcerpt(chapter.sourceNovelText, latestSource, range)
        }
        var typedRevision by remember(target.id) { mutableStateOf<String?>(null) }
        val revised = typedRevision ?: suggestion ?: original
        AlertDialog(
            onDismissRequest = { sourcePanel = null }, containerColor = HuangguoColors.SurfaceCard,
            title = { Text("第 ${target.panelIndex + 1} 格 · 原文对照") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("本话第 ${range.start + 1}–${range.endExclusive} 字 · ${if (range.matchedText) "已匹配" else "估算范围，请核对"}")
                OutlinedTextField(original, {}, readOnly = true, label = { Text("改编时原文") }, maxLines = 4)
                OutlinedTextField(revised, { typedRevision = it }, label = { Text(if (suggestion == null) "修订片段" else "检测到原著修订，请核对") }, maxLines = 5)
                Text("本地重新生成本格提示词和气泡，保留底图并标记待重绘。只修改漫画副本，可撤销。", fontSize = 12.sp)
            } },
            confirmButton = { TextButton(enabled = revised.isNotBlank() && revised != original, onClick = {
                sourcePanel = null
                onRevisePanelSource(chapter, target.id, revised)
            }) { Text("仅改编此格") } },
            dismissButton = { TextButton(onClick = { sourcePanel = null }) { Text("关闭") } }
        )
    }
    val scope = rememberCoroutineScope()

    val selectedCount = orderedPanels.count { selectedIds[it.id] == true }
    val estCost = (selectedCount * estimatedCostPerPanelCny).coerceAtLeast(0.0)

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 680.dp)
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
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(HuangguoColors.AccentSoftBg)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = "分镜预审工作台",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = "先调分镜再出图",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp
                            )
                        }
                        Text(
                            text = "第 ${chapter.chapterNumber} 话 · ${chapter.title}（${orderedPanels.size} 格）",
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

                // 快捷选择条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = {
                            orderedPanels.forEach { panel ->
                                selectedIds[panel.id] = panel.status != ComicPanelStatus.READY || panel.needsRedraw
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("仅选待画/已改", fontSize = 12.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(
                        onClick = { orderedPanels.forEach { selectedIds[it.id] = true } },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("全选(${orderedPanels.size})", fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                    }
                    TextButton(
                        onClick = { orderedPanels.forEach { selectedIds[it.id] = false } },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text("清空", fontSize = 12.sp, color = HuangguoColors.TextMuted)
                    }
                    Spacer(modifier = Modifier.weight(1f))
                    Text(
                        text = "预估 ¥${String.format(Locale.US, "%.2f", estCost)}",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(orderedPanels, key = { _, p -> p.id }) { idx, panel ->
                        val isSelected = selectedIds[panel.id] == true
                        val expected = editingPanel?.takeIf { it.id == panel.id }
                        val statusColor = when {
                            panel.needsRedraw -> HuangguoColors.MangoGold
                            panel.status == ComicPanelStatus.READY -> HuangguoColors.EmeraldDone
                            panel.status == ComicPanelStatus.FAILED -> HuangguoColors.CrimsonHot
                            else -> HuangguoColors.TextMuted
                        }
                        val statusLabel = when {
                            panel.needsRedraw -> "提示词已改"
                            panel.status == ComicPanelStatus.READY -> "已出图"
                            panel.status == ComicPanelStatus.FAILED -> "失败"
                            else -> "待绘制"
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (isSelected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                    shape = RoundedCornerShape(16.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { selectedIds[panel.id] = it },
                                    colors = CheckboxDefaults.colors(checkedColor = HuangguoColors.MangoGold)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "第 ${idx + 1} 格",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "${panel.aspect.ratioLabel} · ${panel.cameraAngle.ifBlank { "中景" }}",
                                            color = HuangguoColors.TextSecondary,
                                            fontSize = 11.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = statusLabel,
                                        color = statusColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                IconButton(
                                    onClick = { onMovePanelUp(panel.id) },
                                    enabled = editingPanel == null && idx > 0,
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowUp,
                                        contentDescription = "上移",
                                        tint = if (idx > 0) HuangguoColors.TextSecondary else HuangguoColors.TextMuted.copy(alpha = 0.4f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onMovePanelDown(panel.id) },
                                    enabled = editingPanel == null && idx < orderedPanels.lastIndex,
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "下移",
                                        tint = if (idx < orderedPanels.lastIndex) HuangguoColors.TextSecondary else HuangguoColors.TextMuted.copy(alpha = 0.4f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            panel.sourceRange?.let { range ->
                                if (range.excerpt(chapter.sourceNovelText).isNotBlank()) {
                                    TextButton(onClick = { sourcePanel = panel }, enabled = editingPanel == null) {
                                        Text("原文 ${range.start + 1}–${range.endExclusive} 字 · ${if (range.matchedText) "对照" else "估算"}与局部改编")
                                    }
                                }
                            }
                            if (expected == null) {
                                Text(
                                    text = panel.visualPrompt,
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 17.5.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.InsetSurface)
                                        .clickable(enabled = editingPanel == null) { startEditing(panel) }
                                        .padding(10.dp)
                                )
                            } else {
                                OutlinedTextField(
                                    value = promptDraft,
                                    onValueChange = { promptDraft = it },
                                    label = { Text("画面分镜描述") },
                                    minLines = 2,
                                    maxLines = 5,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                                    )
                                )
                                OutlinedTextField(
                                    value = cameraDraft,
                                    onValueChange = { cameraDraft = it },
                                    label = { Text("景别与视角") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        ComicPanelAspect.WIDE_16_9,
                                        ComicPanelAspect.ULTRAWIDE_21_9,
                                        ComicPanelAspect.TALL_9_16,
                                        ComicPanelAspect.PORTRAIT_3_4
                                    ).forEach { aspect ->
                                        val active = aspectDraft == aspect
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                .clickable { aspectDraft = aspect }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(
                                                text = aspect.ratioLabel,
                                                color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.weight(1f))
                                    TextButton(
                                        onClick = { editingPanel = null },
                                        enabled = !savingInline
                                    ) {
                                        Text("取消", fontSize = 12.sp)
                                    }
                                    Button(
                                        onClick = {
                                            if (savingInline) return@Button
                                            val draft = expected.copy(
                                                visualPrompt = promptDraft.trim().ifBlank { expected.visualPrompt },
                                                cameraAngle = cameraDraft.trim().ifBlank { expected.cameraAngle },
                                                aspect = aspectDraft
                                            )
                                            savingInline = true
                                            scope.launch {
                                                try {
                                                    val res = onSavePanelDraft(expected, draft)
                                                    if (res.isSuccess) editingPanel = null
                                                    else saveError = res.exceptionOrNull()?.message ?: "保存失败，请重新打开分格"
                                                } finally {
                                                    savingInline = false
                                                }
                                            }
                                        },
                                        enabled = !savingInline,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                                    ) {
                                        Text(if (savingInline) "保存中…" else "保存", fontSize = 12.sp, color = Color.White)
                                    }
                                }
                            }

                            if (panel.bubbles.isNotEmpty()) {
                                Text(
                                    text = "对白（${panel.bubbles.size}）：" +
                                        panel.bubbles.joinToString(" / ") { b ->
                                            val sp = b.speaker.trim().takeIf { it.isNotEmpty() }?.let { "$it：" }.orEmpty()
                                            "$sp${b.text}"
                                        },
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.5.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TextButton(
                                    onClick = { startEditing(panel) },
                                    enabled = editingPanel == null,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("改写分镜", fontSize = 11.5.sp, color = HuangguoColors.TextPrimary)
                                }
                                TextButton(
                                    onClick = { onSplitPanel(panel.id) },
                                    enabled = editingPanel == null,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text("拆成两格", fontSize = 11.5.sp, color = HuangguoColors.SkyProcessing)
                                }
                                if (idx < orderedPanels.lastIndex) {
                                    TextButton(
                                        onClick = { onMergeWithNextPanel(panel.id, orderedPanels[idx + 1].id) },
                                        enabled = editingPanel == null,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                    ) {
                                        Text("与下格合并", fontSize = 11.5.sp, color = HuangguoColors.TextSecondary)
                                    }
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                OutlinedButton(
                                    onClick = { onTestRenderSinglePanel(panel.id) },
                                    enabled = editingPanel == null,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    shape = RoundedCornerShape(999.dp)
                                ) {
                                    Text(
                                        text = if (panel.status == ComicPanelStatus.READY) "重绘此格" else "单格试画",
                                        fontSize = 11.5.sp,
                                        color = HuangguoColors.MangoGold,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)
                editingPanel?.let { target ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(saveError ?: "请先保存或取消第 ${target.panelIndex + 1} 格的修改，再出图。",
                            modifier = Modifier.weight(1f), fontSize = 12.sp,
                            color = if (saveError == null) HuangguoColors.TextMuted else HuangguoColors.CrimsonHot)
                        TextButton(onClick = { editingPanel = null }, enabled = !savingInline) { Text("取消编辑") }
                    }
                }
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
                        onClick = {
                            val chosen = orderedPanels.filter { selectedIds[it.id] == true }.map { it.id }.toSet()
                            if (chosen.isNotEmpty()) {
                                onRenderSelectedPanels(chosen)
                            }
                        },
                        enabled = selectedCount > 0 && editingPanel == null,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SandContainer
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = " 渲染已勾选 $selectedCount 格（预估 ¥${String.format(Locale.US, "%.2f", estCost)}）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
