package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicSourceMap
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch
import java.util.Locale

private const val STORYBOARD_MODEL_SUNBURST = "gpt-image-2.6-sunburst"
private const val STORYBOARD_MODEL_FLASH = "agnes-image-2.5-flash"

private fun storyboardModelOverrideBadge(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    return when (trimmed) {
        STORYBOARD_MODEL_SUNBURST -> "Sunburst"
        STORYBOARD_MODEL_FLASH -> "Flash"
        else -> if (trimmed.length > 14) "${trimmed.take(14)}…" else trimmed
    }
}

private val storyboardAspectChoices = ComicPanelAspect.entries.toList()

private data class StoryboardPanelStatus(
    val label: String,
    val ink: Color,
    val background: Color
)

/** Synchronous tap gate so a fast double-tap cannot submit the same draft twice. */
private class StoryboardSaveGate {
    var claimed: Boolean = false
}

private fun storyboardPanelStatus(panel: ComicPanel): StoryboardPanelStatus = when {
    panel.needsRedraw -> StoryboardPanelStatus("已改", HuangguoColors.WarningInk, HuangguoColors.WarningSoftBg)
    panel.status == ComicPanelStatus.READY ->
        StoryboardPanelStatus("已出图", HuangguoColors.EmeraldDone, HuangguoColors.SuccessSoftBg)
    panel.status == ComicPanelStatus.FAILED ->
        StoryboardPanelStatus("失败", HuangguoColors.CrimsonHot, HuangguoColors.ErrorSoftBg)
    panel.status == ComicPanelStatus.RENDERING ->
        StoryboardPanelStatus("绘制中", HuangguoColors.MangoGold, HuangguoColors.AccentSoftBg)
    else -> StoryboardPanelStatus("待画", HuangguoColors.TextSecondary, HuangguoColors.SandContainer)
}

/**
 * 出图前分镜预审工作台（Stage 1 Feature 01）：
 * 先逐格核对画面描述与对白，默认勾选待画与已改分格；常用动作（改写、单格试画）直接可达，
 * 拆分/合并/移动/原文对照等高级操作收进每格“更多”，底部固定显示已选数量、预估成本与出图主按钮。
 * 支持按勾选分格精准局部渲染或先单格试画，保持费用统计与断点恢复由宿主路由继续处理。
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val selectedIds = remember(chapter.projectId, chapter.id, chapter.createdAtMs) { mutableStateMapOf<String, Boolean>() }
    fun isPanelSelected(panel: ComicPanel) = selectedIds[panel.id]
        ?: (panel.status != ComicPanelStatus.READY || panel.needsRedraw)
    val modifiedCount = orderedPanels.count { it.needsRedraw }
    val readyCount = orderedPanels.count { !it.needsRedraw && it.status == ComicPanelStatus.READY }
    val pendingCount = orderedPanels.count { !it.needsRedraw && it.status != ComicPanelStatus.READY }
    val sunburstCount = orderedPanels.count { it.modelOverride.trim() == STORYBOARD_MODEL_SUNBURST }
    val flashCount = orderedPanels.count { it.modelOverride.trim() == STORYBOARD_MODEL_FLASH }

    var editingPanel by remember(chapter.id, chapter.createdAtMs) { mutableStateOf<ComicPanel?>(null) }
    // Keyed by the edited panel so a retry keeps the failure visible, while cancel/reopen clears it.
    val submission = remember(chapter.id, chapter.createdAtMs, editingPanel?.id) { ComicFormSubmission() }
    val saveGate = remember(chapter.id, chapter.createdAtMs, editingPanel?.id) { StoryboardSaveGate() }
    val saving = submission.busy
    val saveError = submission.error
    var promptDraft by remember { mutableStateOf("") }
    var aspectDraft by remember { mutableStateOf(ComicPanelAspect.WIDE_16_9) }
    var cameraDraft by remember { mutableStateOf("") }
    var modelOverrideDraft by remember { mutableStateOf("") }
    fun startEditing(panel: ComicPanel) {
        if (editingPanel != null || submission.busy) return
        editingPanel = panel
        promptDraft = panel.visualPrompt
        aspectDraft = panel.aspect
        cameraDraft = panel.cameraAngle
        modelOverrideDraft = panel.modelOverride
    }
    var sourcePanel by remember(chapter.id, chapter.createdAtMs, chapter.contentVersion) { mutableStateOf<ComicPanel?>(null) }
    // 拆格/合并会改变分格结构并触发重绘，先二次确认再派发，避免误触直接改动。
    var pendingStructure by remember(chapter.id, chapter.createdAtMs) {
        mutableStateOf<StoryboardStructureAction?>(null)
    }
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

    pendingStructure?.let { action ->
        val isSplit = action is StoryboardStructureAction.Split
        AlertDialog(
            onDismissRequest = { pendingStructure = null },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text(if (isSplit) "确认拆分此格？" else "确认合并下一格？") },
            text = {
                Text(
                    if (isSplit) {
                        "拆分后两格都需要重新生图并标记待重绘，原有画面与气泡会按新分格重新分配。"
                    } else {
                        "合并后合成一格需要重新生图并标记待重绘，下一格的画面与气泡会并入本格。"
                    },
                    fontSize = 12.5.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val chosen = action
                    pendingStructure = null
                    when (chosen) {
                        is StoryboardStructureAction.Split -> onSplitPanel(chosen.panelId)
                        is StoryboardStructureAction.Merge -> onMergeWithNextPanel(chosen.firstPanelId, chosen.secondPanelId)
                    }
                }) { Text(if (isSplit) "确认拆分" else "确认合并") }
            },
            dismissButton = {
                TextButton(onClick = { pendingStructure = null }) { Text("保留原样") }
            }
        )
    }

    val selectedCount = orderedPanels.count { isPanelSelected(it) }
    val estCost = (selectedCount * estimatedCostPerPanelCny).coerceAtLeast(0.0)
    val costText = String.format(Locale.US, "%.2f", estCost)
    val actionsLocked = editingPanel != null || saving || pendingStructure != null

    StudioBottomSheet(onDismiss = { if (!saving) onDismiss() }) {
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
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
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
                                    text = "出图前检查",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = "分镜预审 · 默认勾选待画/已改",
                                modifier = Modifier.weight(1f),
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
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
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            StoryboardCountChip(
                                label = "已改",
                                count = modifiedCount,
                                ink = HuangguoColors.WarningInk,
                                background = HuangguoColors.WarningSoftBg
                            )
                            StoryboardCountChip(
                                label = "待画",
                                count = pendingCount,
                                ink = HuangguoColors.TextPrimary,
                                background = HuangguoColors.SandContainer
                            )
                            StoryboardCountChip(
                                label = "已出图",
                                count = readyCount,
                                ink = HuangguoColors.EmeraldDone,
                                background = HuangguoColors.SuccessSoftBg
                            )
                            if (sunburstCount > 0) {
                                StoryboardCountChip(
                                    label = "Sunburst",
                                    count = sunburstCount,
                                    ink = HuangguoColors.MangoGold,
                                    background = HuangguoColors.AccentSoftBg
                                )
                            }
                            if (flashCount > 0) {
                                StoryboardCountChip(
                                    label = "Flash",
                                    count = flashCount,
                                    ink = HuangguoColors.SkyProcessing,
                                    background = HuangguoColors.InsetSurface
                                )
                            }
                        }
                    }
                    IconButton(onClick = onDismiss, enabled = !saving) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = if (saving) HuangguoColors.TextMuted.copy(alpha = 0.4f) else HuangguoColors.TextSecondary
                        )
                    }
                }

                // 快捷选择条（窄屏自动换行，避免横向挤压）
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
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
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(orderedPanels, key = { _, p -> p.id }) { idx, panel ->
                        val isSelected = isPanelSelected(panel)
                        val expected = editingPanel?.takeIf { it.id == panel.id }
                        val status = storyboardPanelStatus(panel)
                        var moreOpen by remember(panel.id) { mutableStateOf(false) }
                        val sourceRange = panel.sourceRange?.takeIf {
                            it.excerpt(chapter.sourceNovelText).isNotBlank()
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
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { selectedIds[panel.id] = it },
                                    colors = CheckboxDefaults.colors(checkedColor = HuangguoColors.MangoGold)
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "第 ${idx + 1} 格",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        storyboardModelOverrideBadge(panel.modelOverride)?.let { modelBadge ->
                                            val isSunburst = panel.modelOverride.trim() == STORYBOARD_MODEL_SUNBURST
                                            StoryboardStatusPill(
                                                label = modelBadge,
                                                ink = if (isSunburst) HuangguoColors.MangoGold else HuangguoColors.SkyProcessing,
                                                background = if (isSunburst) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface
                                            )
                                        }
                                        panel.gutterTransition?.takeIf { it != WebtoonGutterTransition.DEFAULT }?.let { trans ->
                                            StoryboardStatusPill(
                                                label = trans.shortBadge.ifBlank { trans.label },
                                                ink = HuangguoColors.TextSecondary,
                                                background = HuangguoColors.SandContainer
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${panel.aspect.ratioLabel} · ${panel.cameraAngle.ifBlank { "中景" }}",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onMovePanelUp(panel.id) },
                                    enabled = idx > 0 && !actionsLocked,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowUp,
                                        contentDescription = "上移",
                                        tint = if (idx > 0 && !actionsLocked) {
                                            HuangguoColors.TextSecondary
                                        } else {
                                            HuangguoColors.TextMuted.copy(alpha = 0.35f)
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = { onMovePanelDown(panel.id) },
                                    enabled = idx < orderedPanels.lastIndex && !actionsLocked,
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = "下移",
                                        tint = if (idx < orderedPanels.lastIndex && !actionsLocked) {
                                            HuangguoColors.TextSecondary
                                        } else {
                                            HuangguoColors.TextMuted.copy(alpha = 0.35f)
                                        },
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                StoryboardStatusPill(
                                    label = status.label,
                                    ink = status.ink,
                                    background = status.background
                                )
                            }

                            if (expected == null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.InsetSurface)
                                        .clickable(enabled = !actionsLocked) { startEditing(panel) }
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "画面描述",
                                            modifier = Modifier.weight(1f),
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (!actionsLocked) {
                                            Text(
                                                text = "点按编辑",
                                                color = HuangguoColors.MangoGold,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    }
                                    Text(
                                        text = panel.visualPrompt.ifBlank { "（未填写画面描述）" },
                                        color = if (panel.visualPrompt.isBlank()) HuangguoColors.TextMuted else HuangguoColors.TextPrimary,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            } else {
                                OutlinedTextField(
                                    value = promptDraft,
                                    onValueChange = { promptDraft = it },
                                    label = { Text("画面分镜描述") },
                                    enabled = !saving,
                                    minLines = 3,
                                    maxLines = 6,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle,
                                        disabledBorderColor = HuangguoColors.BorderSubtle,
                                        focusedLabelColor = HuangguoColors.MangoGold
                                    )
                                )
                                OutlinedTextField(
                                    value = cameraDraft,
                                    onValueChange = { cameraDraft = it },
                                    label = { Text("景别与视角") },
                                    enabled = !saving,
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = HuangguoColors.MangoGold,
                                        unfocusedBorderColor = HuangguoColors.BorderSubtle,
                                        disabledBorderColor = HuangguoColors.BorderSubtle,
                                        focusedLabelColor = HuangguoColors.MangoGold
                                    )
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "画幅比例",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        storyboardAspectChoices.forEach { aspect ->
                                            val active = aspectDraft == aspect
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                                                    .clickable(enabled = !saving) { aspectDraft = aspect }
                                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Text(
                                                    text = aspect.ratioLabel,
                                                    color = if (active) Color.White else HuangguoColors.TextPrimary,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }
                                        }
                                    }
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "单格生图模型（双模型分层）",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        listOf(
                                            "" to "默认",
                                            STORYBOARD_MODEL_SUNBURST to "Sunburst",
                                            STORYBOARD_MODEL_FLASH to "Flash"
                                        ).forEach { (id, label) ->
                                            WarmSelectablePill(
                                                label = label,
                                                selected = modelOverrideDraft.trim() == id,
                                                onClick = { if (!saving) modelOverrideDraft = id }
                                            )
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = { editingPanel = null },
                                        enabled = !saving,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(999.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = "取消",
                                            fontSize = 12.5.sp,
                                            color = if (saving) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                                            maxLines = 1
                                        )
                                    }
                                    Button(
                                        onClick = {
                                            if (saving || saveGate.claimed) return@Button
                                            saveGate.claimed = true
                                            val draft = expected.copy(
                                                visualPrompt = promptDraft.trim().ifBlank { expected.visualPrompt },
                                                cameraAngle = cameraDraft.trim().ifBlank { expected.cameraAngle },
                                                aspect = aspectDraft,
                                                modelOverride = modelOverrideDraft.trim()
                                            )
                                            scope.launch {
                                                try {
                                                    submission.submit(
                                                        label = "保存分镜",
                                                        action = { onSavePanelDraft(expected, draft).getOrThrow() },
                                                        onSuccess = { editingPanel = null }
                                                    )
                                                } finally {
                                                    saveGate.claimed = false
                                                }
                                            }
                                        },
                                        enabled = !saving,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(999.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = when {
                                                saving -> "保存中…"
                                                saveError != null -> "重试保存"
                                                else -> "保存修改"
                                            },
                                            fontSize = 12.5.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            if (panel.bubbles.isNotEmpty()) {
                                StoryboardBubbleSection(bubbles = panel.bubbles)
                            }

                            if (expected == null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    OutlinedButton(
                                        onClick = { startEditing(panel) },
                                        enabled = !actionsLocked,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(999.dp),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = "改写分镜",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (actionsLocked) HuangguoColors.TextMuted else HuangguoColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onTestRenderSinglePanel(panel.id) },
                                        enabled = !actionsLocked,
                                        modifier = Modifier.weight(1f),
                                        shape = RoundedCornerShape(999.dp),
                                        border = BorderStroke(
                                            width = 1.dp,
                                            color = if (actionsLocked) {
                                                HuangguoColors.BorderSubtle
                                            } else {
                                                HuangguoColors.MangoGold.copy(alpha = 0.65f)
                                            }
                                        ),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = HuangguoColors.MangoGold),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = if (panel.status == ComicPanelStatus.READY) "重绘此格" else "单格试画",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (actionsLocked) HuangguoColors.TextMuted else HuangguoColors.MangoGold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Box(modifier = Modifier.weight(1f)) {
                                        OutlinedButton(
                                            onClick = { moreOpen = true },
                                            enabled = !actionsLocked,
                                            modifier = Modifier.fillMaxWidth(),
                                            shape = RoundedCornerShape(999.dp),
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 7.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreVert,
                                                contentDescription = null,
                                                tint = if (actionsLocked) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = "更多",
                                                fontSize = 12.sp,
                                                color = if (actionsLocked) HuangguoColors.TextMuted else HuangguoColors.TextSecondary,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = moreOpen && !actionsLocked,
                                            onDismissRequest = { moreOpen = false },
                                            containerColor = HuangguoColors.SurfaceCard
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text("上移", fontSize = 13.sp, color = HuangguoColors.TextPrimary) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Rounded.KeyboardArrowUp,
                                                        contentDescription = null,
                                                        tint = if (idx > 0) HuangguoColors.TextSecondary else HuangguoColors.TextMuted.copy(alpha = 0.4f),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                enabled = idx > 0 && !actionsLocked,
                                                onClick = {
                                                    moreOpen = false
                                                    onMovePanelUp(panel.id)
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("下移", fontSize = 13.sp, color = HuangguoColors.TextPrimary) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Rounded.KeyboardArrowDown,
                                                        contentDescription = null,
                                                        tint = if (idx < orderedPanels.lastIndex) HuangguoColors.TextSecondary else HuangguoColors.TextMuted.copy(alpha = 0.4f),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                },
                                                enabled = idx < orderedPanels.lastIndex && !actionsLocked,
                                                onClick = {
                                                    moreOpen = false
                                                    onMovePanelDown(panel.id)
                                                }
                                            )
                                            HorizontalDivider(color = HuangguoColors.BorderSubtle)
                                            DropdownMenuItem(
                                                text = { Text("拆成两格", fontSize = 13.sp, color = HuangguoColors.SkyProcessing) },
                                                enabled = !actionsLocked,
                                                onClick = {
                                                    moreOpen = false
                                                    pendingStructure = StoryboardStructureAction.Split(panel.id)
                                                }
                                            )
                                            if (idx < orderedPanels.lastIndex) {
                                                DropdownMenuItem(
                                                    text = { Text("与下格合并", fontSize = 13.sp, color = HuangguoColors.TextPrimary) },
                                                    enabled = !actionsLocked,
                                                    onClick = {
                                                        moreOpen = false
                                                        pendingStructure = StoryboardStructureAction.Merge(
                                                            firstPanelId = panel.id,
                                                            secondPanelId = orderedPanels[idx + 1].id
                                                        )
                                                    }
                                                )
                                            }
                                            sourceRange?.let { range ->
                                                DropdownMenuItem(
                                                    text = {
                                                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                            Text(
                                                                text = "原文对照与局部改编",
                                                                fontSize = 13.sp,
                                                                color = HuangguoColors.MangoGold,
                                                                fontWeight = FontWeight.SemiBold
                                                            )
                                                            Text(
                                                                text = "第 ${range.start + 1}–${range.endExclusive} 字 · ${if (range.matchedText) "已匹配" else "估算范围"}",
                                                                fontSize = 11.sp,
                                                                color = HuangguoColors.TextMuted
                                                            )
                                                        }
                                                    },
                                                    enabled = !actionsLocked,
                                                    onClick = {
                                                        moreOpen = false
                                                        sourcePanel = panel
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                editingPanel?.let { target ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (saveError == null) Color.Transparent else HuangguoColors.ErrorSoftBg)
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = saveError
                                ?: "请先保存或取消第 ${target.panelIndex + 1} 格的修改，再出图。",
                            modifier = Modifier.weight(1f),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = if (saveError == null) HuangguoColors.TextMuted else HuangguoColors.CrimsonHot,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = { editingPanel = null },
                            enabled = !saving,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "取消编辑",
                                fontSize = 12.sp,
                                color = if (saving) HuangguoColors.TextMuted else HuangguoColors.TextSecondary
                            )
                        }
                    }
                }

                // 固定底部操作区：已选格数、预估成本与唯一主按钮
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "已选 $selectedCount 格",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "预估生图成本 ¥$costText",
                            color = HuangguoColors.MangoGold,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Button(
                        onClick = {
                            val chosen = orderedPanels.filter { isPanelSelected(it) }.map { it.id }.toSet()
                            if (chosen.isNotEmpty() && editingPanel == null && !saving) {
                                onRenderSelectedPanels(chosen)
                            }
                        },
                        enabled = selectedCount > 0 && editingPanel == null && !saving,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White,
                            disabledContainerColor = HuangguoColors.SandContainer,
                            disabledContentColor = HuangguoColors.TextMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "为选中的 $selectedCount 格出图",
                            fontSize = 13.5.sp,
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

@Composable
private fun StoryboardCountChip(
    label: String,
    count: Int,
    ink: Color,
    background: Color
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .padding(horizontal = 9.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = label,
            color = ink.copy(alpha = 0.82f),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = count.toString(),
            color = ink,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun StoryboardStatusPill(
    label: String,
    ink: Color,
    background: Color
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = ink,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun StoryboardBubbleSection(bubbles: List<ComicSpeechBubble>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "对白 · ${bubbles.size} 句",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        bubbles.forEach { bubble ->
            val speaker = bubble.speaker.trim()
            val line = bubble.text.trim()
            Text(
                text = buildAnnotatedString {
                    if (speaker.isNotEmpty()) {
                        withStyle(SpanStyle(color = HuangguoColors.TextPrimary, fontWeight = FontWeight.SemiBold)) {
                            append(speaker)
                            append("：")
                        }
                    }
                    append(line.ifEmpty { "（空）" })
                },
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private sealed interface StoryboardStructureAction {
    data class Split(val panelId: String) : StoryboardStructureAction
    data class Merge(val firstPanelId: String, val secondPanelId: String) : StoryboardStructureAction
}
