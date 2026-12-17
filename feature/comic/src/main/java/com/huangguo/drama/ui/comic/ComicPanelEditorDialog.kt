package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.comic.hasPassingScore
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * 单格气泡与元数据轻编辑弹窗：
 * 支持增删改当前分格的 ComicSpeechBubble（说话人、对白文本、气泡类型、含 CUSTOM 的停靠方位与 X/Y 滑块、
 * 字号缩放滑块、尾针方向预设），编辑分格元数据（镜头、登场角色、画幅比例），
 * 提供分格动作条（上移/下移/删格/从相册换图/分享此格），以及可折叠的「微调画面提示词并重绘此格」区域。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicPanelEditorDialog(
    panel: ComicPanel,
    chapterVersion: Long,
    isBusy: Boolean = false,
    onDismiss: () -> Unit,
    onSave: suspend (ComicPanel, ComicPanel) -> Result<Unit>,
    onRegenerate: (promptOverride: String?) -> Unit,
    canMoveUp: Boolean = true,
    canMoveDown: Boolean = true,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onDeletePanel: () -> Unit = {},
    onReplacePanelImage: (() -> Unit)? = null,
    onRestoreImage: (String) -> Unit = {},
    onSharePanel: () -> Unit = {},
    artStyle: ComicArtStyle = ComicArtStyle.MANHWA_PAINTED,
    verticalTextDefault: Boolean = false,
    onOpenInpaintOrCandidates: ((panelId: String, initialTab: Int) -> Unit)? = null,
    onApplyBubbleStyleToChapter: ((bubble: ComicSpeechBubble) -> Unit)? = null,
    onReview: (() -> Unit)? = null,
    onConfirmReplacement: (() -> Unit)? = null,
    onSplit: (() -> Unit)? = null,
    onMergeNext: (() -> Unit)? = null,
    onInsertAfter: (() -> Unit)? = null
) {
    val expected = remember(panel.id, panel.revision) { panel }
    val scope = rememberCoroutineScope()
    var saving by remember(panel.id, panel.revision) { mutableStateOf(false) }
    var saveError by remember(panel.id, panel.revision) { mutableStateOf<String?>(null) }
    var structureAction by remember(panel, chapterVersion) { mutableStateOf<PanelStructureAction?>(null) }
    val editableBubbles = remember(panel.id, panel.revision) {
        mutableStateListOf<ComicSpeechBubble>().apply { addAll(panel.bubbles) }
    }
    var showPromptSection by remember(panel.id, panel.revision) { mutableStateOf(false) }
    var showMetadataSection by remember(panel.id, panel.revision) { mutableStateOf(false) }
    var showDeletePanelConfirm by remember(panel, chapterVersion) { mutableStateOf(false) }

    var promptDraft by remember(panel.id, panel.revision) { mutableStateOf(panel.visualPrompt) }
    var cameraAngleDraft by remember(panel.id, panel.revision) { mutableStateOf(panel.cameraAngle) }
    var charactersDraft by remember(panel.id, panel.revision) {
        mutableStateOf(panel.characterNames.joinToString(", "))
    }
    var aspectDraft by remember(panel.id, panel.revision) { mutableStateOf(panel.aspect) }
    val parsedCharacters = remember(charactersDraft) {
        charactersDraft.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
    }
    val trimmedPrompt = promptDraft.trim().ifBlank { expected.visualPrompt }
    val trimmedCamera = cameraAngleDraft.trim()
    val drawingChanged = trimmedPrompt != expected.visualPrompt || trimmedCamera != expected.cameraAngle ||
        parsedCharacters != expected.characterNames || aspectDraft != expected.aspect
    val hasDraft = drawingChanged || editableBubbles.toList() != expected.bubbles
    val canRestructure = !isBusy && !saving && !hasDraft
    var selectedBubbleIdx by remember(panel.id, panel.revision) { mutableIntStateOf(0) }
    var dragTailMode by remember(panel.id, panel.revision) { mutableStateOf(false) }

    val allAnchors = remember { ComicBubbleAnchor.entries.toList() }
    val repairSuggestion = remember(panel) { ComicGenerationPipeline.suggestedRepairPromptFor(panel) }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .imePadding()
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 弹窗顶栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "第 ${panel.panelIndex + 1} 格 · 气泡与分格编辑",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                saving -> "正在保存分格…"
                                saveError != null -> "保存失败，修改已保留。$saveError"
                                isBusy -> "漫画任务进行中，完成后可保存修改"
                                else -> "修改气泡与元数据不重新生图，0 费用即时生效"
                            },
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                    IconButton(onClick = { if (!saving) onDismiss() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 分格快捷动作条：上移 / 下移 / 删格 / 从相册换图 / 分享此格
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.InsetSurface)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PanelActionChip(
                        label = "上移",
                        enabled = canMoveUp && !isBusy && !saving,
                        onClick = onMoveUp
                    )
                    PanelActionChip(
                        label = "下移",
                        enabled = canMoveDown && !isBusy && !saving,
                        onClick = onMoveDown
                    )
                    if (onReplacePanelImage != null) PanelActionChip(
                        label = "从相册换图",
                        enabled = !isBusy && !saving,
                        onClick = onReplacePanelImage
                    )
                    PanelActionChip(
                        label = "分享此格",
                        enabled = true,
                        onClick = onSharePanel
                    )
                    if (onOpenInpaintOrCandidates != null) {
                        PanelActionChip(
                            label = "局部重绘",
                            enabled = !isBusy && !saving && panel.imagePath.isNotBlank(),
                            onClick = { onOpenInpaintOrCandidates(panel.id, 0) }
                        )
                        PanelActionChip(
                            label = "多方案抽卡",
                            enabled = !isBusy && !saving,
                            onClick = { onOpenInpaintOrCandidates(panel.id, 1) }
                        )
                    }
                    PanelActionChip(
                        label = "删格",
                        enabled = !isBusy && !saving,
                        isDestructive = true,
                        onClick = { showDeletePanelConfirm = true }
                    )
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 主体可滚动编辑区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (onSplit != null || onMergeNext != null || onInsertAfter != null) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (onSplit != null) PanelActionChip(PanelStructureAction.SPLIT.label, enabled = canRestructure,
                                onClick = { structureAction = PanelStructureAction.SPLIT })
                            if (onMergeNext != null) PanelActionChip(PanelStructureAction.MERGE.label, enabled = canRestructure,
                                onClick = { structureAction = PanelStructureAction.MERGE })
                            if (onInsertAfter != null) PanelActionChip("后插一格", enabled = canRestructure,
                                onClick = onInsertAfter)
                        }
                        if (hasDraft) Text("请先保存当前修改，再拆分、合并或插入分格。", color = HuangguoColors.TextMuted)
                    }
                    if (panel.canConfirmReplacement && onConfirmReplacement != null) {
                        Text("请核对替换图与已保存的画面描述。确认后可单独送检。", color = HuangguoColors.WarningInk)
                        TextButton(onClick = onConfirmReplacement, enabled = !isBusy && !saving && !drawingChanged) {
                            Text("确认这张替换图符合描述，转为待检")
                        }
                    }
                    if (panel.qualityStatus != ComicQualityStatus.NOT_CHECKED || panel.failureReason.isNotBlank() ||
                        (panel.status == ComicPanelStatus.READY && !panel.needsRedraw && panel.imagePath.isNotBlank())) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (panel.hasPassingScore(requireVision = true)) {
                                        HuangguoColors.SuccessSoftBg
                                    } else {
                                        HuangguoColors.WarningSoftBg
                                    }
                                )
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = when (panel.qualityStatus) {
                                        ComicQualityStatus.VISION_PASSED -> if (panel.needsVisionReview()) "待视觉复核 · ${panel.qualityScore} 分"
                                            else "AI 视觉质检通过 · ${panel.qualityScore} 分"
                                        ComicQualityStatus.VISION_FAILED -> "AI 视觉质检未通过 · ${panel.qualityScore} 分"
                                        ComicQualityStatus.VISION_ERROR -> "AI 视觉质检异常"
                                        ComicQualityStatus.LOCAL_ONLY -> "本地基础校验 · ${panel.qualityScore} 分"
                                        ComicQualityStatus.NOT_CHECKED -> "质检状态"
                                    },
                                    color = if (panel.hasPassingScore(requireVision = true)) {
                                        HuangguoColors.EmeraldDone
                                    } else {
                                        HuangguoColors.WarningInk
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                PanelQualityBadge(panel = panel)
                            }
                            val feedback = panel.failureReason.ifBlank {
                                if (panel.needsVisionReview()) "请补做视觉质检，沿用当前底图" else panel.recheckResult?.summary.orEmpty()
                            }
                            if (feedback.isNotBlank()) {
                                Text(
                                    text = feedback,
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            if (onReview != null && (panel.needsVisionReview() ||
                                    panel.qualityStatus == ComicQualityStatus.NOT_CHECKED) &&
                                !panel.needsRedraw && panel.status == ComicPanelStatus.READY) {
                                if (drawingChanged) {
                                    Text("画面指令已修改，请先保存或撤回修改后再补检。", color = HuangguoColors.WarningInk)
                                } else {
                                    TextButton(onClick = onReview, enabled = !isBusy && !saving) { Text("仅补检此格，不重绘") }
                                }
                            } else if (repairSuggestion != null) {
                                Button(
                                    onClick = { onRegenerate(repairSuggestion) },
                                    enabled = !isBusy && !saving,
                                    shape = RoundedCornerShape(999.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.MangoGold,
                                        contentColor = Color.White
                                    ),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "按 AI 修复建议重绘此格",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    if (editableBubbles.isNotEmpty() || panel.imagePath.isNotBlank()) {
                        val draftForCheck = remember(panel.id, aspectDraft, editableBubbles.toList(), verticalTextDefault) {
                            ComicChapter(
                                id = "check",
                                projectId = "check",
                                chapterNumber = 1,
                                title = "",
                                readingDirection = if (verticalTextDefault) ComicReadingDirection.RTL else ComicReadingDirection.LTR,
                                panels = listOf(panel.copy(aspect = aspectDraft, bubbles = editableBubbles.toList()))
                            )
                        }
                        val typoWarnings = remember(draftForCheck) {
                            ComicLayoutEngine.inspectBubbleTypographyAndCollisions(draftForCheck)
                        }
                        if (typoWarnings.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(HuangguoColors.WarningSoftBg)
                                    .border(1.dp, HuangguoColors.DecisionStroke, RoundedCornerShape(12.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "排版防碰撞诊断（${typoWarnings.size} 条）",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                typoWarnings.take(3).forEach { w ->
                                    Text(
                                        text = "• ${w.message}",
                                        color = HuangguoColors.TextSecondary,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                        InteractiveBubbleCanvas(
                            panel = panel,
                            aspect = aspectDraft,
                            bubbles = editableBubbles,
                            selectedIndex = selectedBubbleIdx.coerceIn(0, (editableBubbles.size - 1).coerceAtLeast(0)),
                            dragTailMode = dragTailMode,
                            artStyle = artStyle,
                            verticalTextDefault = verticalTextDefault,
                            onToggleDragTailMode = { dragTailMode = it },
                            onSelectBubble = { selectedBubbleIdx = it },
                            onUpdateBubble = { idx, updated ->
                                if (idx in editableBubbles.indices) {
                                    editableBubbles[idx] = updated
                                }
                            }
                        )
                    }

                    if (panel.historyImagePaths.isNotEmpty()) {
                        Text("历史成图 · 点击恢复可复用旧图（0 费用）", color = HuangguoColors.TextSecondary)
                        Text("仅恢复底图，保留当前气泡与画面描述；恢复后需重新质检。", color = HuangguoColors.TextMuted)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(panel.historyImagePaths.distinct(), key = { it }) { path ->
                                Column(modifier = Modifier.width(140.dp)) {
                                    AsyncImage(model = resolveComicImageModel(path), contentDescription = "历史成图",
                                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().height(120.dp))
                                    TextButton(enabled = !isBusy && !saving,
                                        onClick = { onRestoreImage(path) }) { Text("恢复此图") }
                                }
                            }
                        }
                    }
                    if (editableBubbles.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "当前分格暂无对白气泡，点击下方「添加气泡」即可新增。",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        editableBubbles.forEachIndexed { idx, bubble ->
                            BubbleEditorCard(
                                index = idx,
                                bubble = bubble,
                                anchors = allAnchors,
                                isSelected = idx == selectedBubbleIdx.coerceIn(0, (editableBubbles.size - 1).coerceAtLeast(0)),
                                onSelect = { selectedBubbleIdx = idx },
                                onUpdate = { updated ->
                                    selectedBubbleIdx = idx
                                    editableBubbles[idx] = updated
                                },
                                onDelete = {
                                    editableBubbles.removeAt(idx)
                                    selectedBubbleIdx = selectedBubbleIdx.coerceAtMost((editableBubbles.size - 1).coerceAtLeast(0))
                                },
                                onApplyStyleToChapter = onApplyBubbleStyleToChapter?.let { apply ->
                                    { apply(bubble) }
                                }
                            )
                        }
                    }

                    // 添加气泡按钮
                    OutlinedButton(
                        onClick = {
                            val defaultAnchor = if (editableBubbles.size % 2 == 0) {
                                ComicBubbleAnchor.TOP_LEFT
                            } else {
                                ComicBubbleAnchor.BOTTOM_RIGHT
                            }
                            editableBubbles.add(
                                ComicSpeechBubble(
                                    id = "bubble_${UUID.randomUUID().toString().take(8)}",
                                    speaker = panel.characterNames.firstOrNull().orEmpty(),
                                    text = "",
                                    type = ComicBubbleType.SPEECH,
                                    anchor = defaultAnchor,
                                    normalizedX = defaultAnchor.defaultX,
                                    normalizedY = defaultAnchor.defaultY,
                                    tailTowardX = null,
                                    tailTowardY = null,
                                    fontScale = 1.0f
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HuangguoColors.SurfaceCard,
                            contentColor = HuangguoColors.MangoGold
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "添加气泡",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // 折叠区：分格元数据编辑（镜头 / 登场角色 / 画幅比例）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showMetadataSection = !showMetadataSection }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "分格元数据（镜头 / 角色 / 画幅）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showMetadataSection) {
                                    Icons.Rounded.KeyboardArrowUp
                                } else {
                                    Icons.Rounded.KeyboardArrowDown
                                },
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        AnimatedVisibility(visible = showMetadataSection) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = cameraAngleDraft,
                                    onValueChange = { cameraAngleDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("镜头角度（cameraAngle）") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                OutlinedTextField(
                                    value = charactersDraft,
                                    onValueChange = { charactersDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("登场角色（英文或中文逗号分隔）") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                Text(
                                    text = "分格画幅比例",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    ComicPanelAspect.entries.forEach { aspect ->
                                        WarmSelectablePill(
                                            label = aspect.ratioLabel,
                                            selected = aspectDraft == aspect,
                                            onClick = { aspectDraft = aspect }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 折叠区：微调画面提示词并重绘此格
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showPromptSection = !showPromptSection }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "微调画面提示词并重绘此格",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showPromptSection) {
                                    Icons.Rounded.KeyboardArrowUp
                                } else {
                                    Icons.Rounded.KeyboardArrowDown
                                },
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        AnimatedVisibility(visible = showPromptSection) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (panel.safeZoneHint.isNotBlank()) {
                                    Text(
                                        text = "构图留白提示：${panel.safeZoneHint}",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp
                                    )
                                }
                                OutlinedTextField(
                                    value = promptDraft,
                                    onValueChange = { promptDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("画面提示词") },
                                    minLines = 3,
                                    maxLines = 6,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )
                                Button(
                                    onClick = {
                                        val trimmed = promptDraft.trim()
                                        val override = trimmed.takeIf { it.isNotBlank() && it != panel.visualPrompt }
                                        onRegenerate(override)
                                    },
                                    enabled = !isBusy && !saving,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.SandContainer,
                                        contentColor = HuangguoColors.TextPrimary
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "按提示词重绘此格",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 底部保存动作条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { if (!saving) onDismiss() }) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = {
                            if (saving || isBusy) return@Button
                            val draft = expected.copy(
                                visualPrompt = trimmedPrompt,
                                cameraAngle = trimmedCamera,
                                characterNames = parsedCharacters,
                                aspect = aspectDraft,
                                bubbles = editableBubbles.filter { it.text.isNotBlank() }
                            )
                            saving = true
                            scope.launch {
                                try {
                                    saveError = null
                                    onSave(expected, draft).getOrThrow()
                                    onDismiss()
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (failure: Exception) {
                                    saveError = failure.message?.take(120)?.takeIf { it.isNotBlank() } ?: "请核对分格版本后重试。"
                                } finally { saving = false }
                            }
                        },
                        enabled = !isBusy && !saving,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = "保存修改（0 费用即时生效）",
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

    structureAction?.let { action ->
        val split = action == PanelStructureAction.SPLIT
        AlertDialog(
            onDismissRequest = { structureAction = null },
            title = { Text("${action.label}？") },
            text = { Text(if (split) "对白将分到相邻两格，新分格需要绘制。" else "将合并画面描述及对白并移除下一格，请重新核对画稿。") },
            confirmButton = {
                TextButton(enabled = canRestructure, onClick = {
                    if (structureAction != null) {
                        structureAction = null
                        if (split) onSplit?.invoke() else onMergeNext?.invoke()
                    }
                }) { Text("确认${action.label}") }
            },
            dismissButton = { TextButton(onClick = { structureAction = null }) { Text("保留原样") } }
        )
    }
    if (showDeletePanelConfirm) {
        AlertDialog(
            onDismissRequest = { showDeletePanelConfirm = false },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "删除第 ${panel.panelIndex + 1} 格？",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "确认从此话中移除该分格及其对白气泡吗？",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeletePanelConfirm = false
                        onDeletePanel()
                    },
                    enabled = !isBusy && !saving,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text(text = "确认删除", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeletePanelConfirm = false }) {
                    Text(text = "取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

private enum class PanelStructureAction(val label: String) {
    SPLIT("拆分此格"), MERGE("合并下一格")
}

@Composable
private fun PanelActionChip(
    label: String,
    enabled: Boolean,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        !enabled -> HuangguoColors.InsetSurface
        isDestructive -> HuangguoColors.ErrorSoftBg
        else -> HuangguoColors.SurfaceCard
    }
    val borderColor = when {
        !enabled -> HuangguoColors.BorderSubtle
        isDestructive -> HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
        else -> HuangguoColors.BorderSubtle
    }
    val textColor = when {
        !enabled -> HuangguoColors.TextMuted
        isDestructive -> HuangguoColors.CrimsonHot
        else -> HuangguoColors.TextPrimary
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
