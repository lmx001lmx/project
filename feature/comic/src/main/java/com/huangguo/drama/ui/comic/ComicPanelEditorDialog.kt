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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.huangguo.drama.agent.VisionDefectBox
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicOcclusionRegion
import com.huangguo.drama.comic.ComicOcclusionStyle
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicLightingKey
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.comic.ComicTypographyConfig
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.UUID
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.needsVisionReview
import com.huangguo.drama.comic.hasPassingScore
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
    onInsertAfter: (() -> Unit)? = null,
    workspacePanels: List<ComicPanel> = emptyList(),
    repairNotes: Map<String, String> = emptyMap(),
    onSelectPanel: (String) -> Unit = {},
    fullPage: Boolean = false,
    chapterPostProcess: ComicTonePostProcess? = null,
    typography: ComicTypographyConfig? = null,
    onRedrawWithModel: ((promptOverride: String?) -> Unit)? = null
) {
    // 保存分格不会递增 revision：合并基线必须跟随最新看到的分格刷新，否则二次保存会被判为「已被修改」。
    // 状态只按 panel.id 复位，revision 变化时由下方 LaunchedEffect 决定是否采纳新分格，避免外部更新抹掉未保存草稿。
    var baseline by remember(panel.id) { mutableStateOf(panel) }
    var lastSeenPanel by remember(panel.id) { mutableStateOf(panel) }
    val scope = rememberCoroutineScope()
    var saving by remember(panel.id) { mutableStateOf(false) }
    var saveError by remember(panel.id) { mutableStateOf<String?>(null) }
    var structureAction by remember(panel.id) { mutableStateOf<PanelStructureAction?>(null) }
    var pendingBlankAction by remember(panel.id) { mutableStateOf<PanelPendingAction?>(null) }
    var pendingStyleBubble by remember(panel.id) { mutableStateOf<ComicSpeechBubble?>(null) }
    var showDiscardConfirm by remember(panel.id) { mutableStateOf(false) }
    val editableBubbles = remember(panel.id) {
        mutableStateListOf<ComicSpeechBubble>().apply { addAll(panel.bubbles) }
    }
    val bubbleUndo = remember(panel.id) { mutableStateListOf<List<ComicSpeechBubble>>() }
    val bubbleRedo = remember(panel.id) { mutableStateListOf<List<ComicSpeechBubble>>() }
    var lastCheckpointAtMs by remember(panel.id) { mutableStateOf(0L) }
    var lastCheckpointKey by remember(panel.id) { mutableStateOf<String?>(null) }
    fun checkpointBubbles(coalesceKey: String? = null) {
        val now = android.os.SystemClock.uptimeMillis()
        val isCoalesced = coalesceKey != null &&
            coalesceKey == lastCheckpointKey &&
            now - lastCheckpointAtMs < 600L &&
            bubbleUndo.isNotEmpty()
        lastCheckpointAtMs = now
        lastCheckpointKey = coalesceKey
        if (isCoalesced) {
            bubbleRedo.clear()
            return
        }
        val snapshot = editableBubbles.toList()
        if (bubbleUndo.lastOrNull() != snapshot) bubbleUndo.add(snapshot)
        while (bubbleUndo.size > 50) bubbleUndo.removeAt(0)
        bubbleRedo.clear()
    }
    var showPromptSection by remember(panel.id) { mutableStateOf(false) }
    var showMetadataSection by remember(panel.id) { mutableStateOf(false) }
    var showDeletePanelConfirm by remember(panel.id) { mutableStateOf(false) }

    var promptDraft by remember(panel.id) { mutableStateOf(panel.visualPrompt) }
    var cameraAngleDraft by remember(panel.id) { mutableStateOf(panel.cameraAngle) }
    var charactersDraft by remember(panel.id) {
        mutableStateOf(panel.characterNames.joinToString(", "))
    }
    var effectsDraft by remember(panel.id) { mutableStateOf(panel.effects) }
    var aspectDraft by remember(panel.id) { mutableStateOf(panel.aspect) }
    var lightingKeyDraft by remember(panel.id) { mutableStateOf(panel.lightingKey) }
    var accentColorHintDraft by remember(panel.id) { mutableStateOf(panel.accentColorHint) }
    var modelOverrideDraft by remember(panel.id) { mutableStateOf(panel.modelOverride) }
    var compareHistoryPath by remember(panel.id) { mutableStateOf<String?>(null) }
    var previewImagePath by remember(panel.id) { mutableStateOf<String?>(null) }
    var gutterTransitionDraft by remember(panel.id) { mutableStateOf(panel.gutterTransition ?: WebtoonGutterTransition.DEFAULT) }
    var gutterMultiplierDraft by remember(panel.id) { mutableStateOf(panel.gutterHeightMultiplier) }
    var actionBeatDraft by remember(panel.id) { mutableStateOf(panel.actionBeat) }
    var plannedDraft by remember(panel.id) { mutableStateOf(panel.plannedStates) }
    var eyeLineDraft by remember(panel.id) { mutableStateOf(panel.eyeLine) }
    val editableOcclusions = remember(panel.id) {
        mutableStateListOf<ComicOcclusionRegion>().apply { addAll(panel.occlusionRegions) }
    }
    var showOcclusionSection by remember(panel.id) { mutableStateOf(panel.occlusionRegions.isNotEmpty()) }
    val parsedCharacters = remember(charactersDraft) {
        charactersDraft.split(",", "，").map { it.trim() }.filter { it.isNotEmpty() }
    }
    val trimmedPrompt = promptDraft.trim().ifBlank { baseline.visualPrompt }
    val trimmedCamera = cameraAngleDraft.trim()
    val trimmedAccentHint = accentColorHintDraft.trim()
    val trimmedModelOverride = modelOverrideDraft.trim()
    val effectiveGutterTransition = gutterTransitionDraft.takeIf { it != WebtoonGutterTransition.DEFAULT }
    val drawingChanged = trimmedPrompt != baseline.visualPrompt || trimmedCamera != baseline.cameraAngle ||
        parsedCharacters != baseline.characterNames || aspectDraft != baseline.aspect ||
        lightingKeyDraft != baseline.lightingKey || trimmedAccentHint != baseline.accentColorHint ||
        trimmedModelOverride != baseline.modelOverride || actionBeatDraft != baseline.actionBeat ||
        eyeLineDraft != baseline.eyeLine || plannedDraft != baseline.plannedStates
    val hasDraft = drawingChanged || editableBubbles.toList() != baseline.bubbles || effectsDraft != baseline.effects ||
        editableOcclusions.toList() != baseline.occlusionRegions ||
        effectiveGutterTransition != baseline.gutterTransition ||
        kotlin.math.abs(gutterMultiplierDraft - baseline.gutterHeightMultiplier) > 0.01f
    val canRestructure = !isBusy && !saving && !hasDraft
    var selectedBubbleIdx by remember(panel.id) { mutableIntStateOf(0) }
    var dragTailMode by remember(panel.id) { mutableStateOf(false) }

    val allAnchors = remember { ComicBubbleAnchor.entries.toList() }
    val repairSuggestion = remember(panel) { ComicGenerationPipeline.suggestedRepairPromptFor(panel) }

    // 外部更新（如重绘完成、换图、其他端保存）会换掉 panel：基线始终跟随最新分格，
    // 但只有用户没有未保存草稿时才用新分格覆盖编辑区，避免静默丢失编辑。
    LaunchedEffect(panel, saving) {
        if (saving || panel == lastSeenPanel) return@LaunchedEffect
        val pristine = !hasDraft
        lastSeenPanel = panel
        baseline = panel
        if (pristine) {
            promptDraft = panel.visualPrompt
            cameraAngleDraft = panel.cameraAngle
            charactersDraft = panel.characterNames.joinToString(", ")
            effectsDraft = panel.effects
            aspectDraft = panel.aspect
            lightingKeyDraft = panel.lightingKey
            accentColorHintDraft = panel.accentColorHint
            modelOverrideDraft = panel.modelOverride
            gutterTransitionDraft = panel.gutterTransition ?: WebtoonGutterTransition.DEFAULT
            gutterMultiplierDraft = panel.gutterHeightMultiplier
            actionBeatDraft = panel.actionBeat
            eyeLineDraft = panel.eyeLine
            plannedDraft = panel.plannedStates
            editableBubbles.clear()
            editableBubbles.addAll(panel.bubbles)
            editableOcclusions.clear()
            editableOcclusions.addAll(panel.occlusionRegions)
            bubbleUndo.clear(); bubbleRedo.clear()
        }
    }

    fun dispatchPending(action: PanelPendingAction, saved: ComicPanel) {
        when (action) {
            PanelPendingAction.Dismiss -> onDismiss()
            is PanelPendingAction.Switch -> onSelectPanel(action.id)
            PanelPendingAction.ReplaceImage -> onReplacePanelImage?.invoke()
            is PanelPendingAction.Regenerate -> {
                val callback = if (action.withSelectedModel) onRedrawWithModel ?: onRegenerate else onRegenerate
                callback(action.promptOverride)
            }
            is PanelPendingAction.ApplyStyle -> {
                val target = saved.bubbles.firstOrNull { it.id == action.bubbleId }
                if (target != null) {
                    onApplyBubbleStyleToChapter?.invoke(target)
                } else {
                    saveError = "该气泡已不在本分格，未同步字号样式。"
                }
            }
            is PanelPendingAction.RestoreImage -> onRestoreImage(action.path)
            is PanelPendingAction.OpenInpaint -> onOpenInpaintOrCandidates?.invoke(saved.id, action.initialTab)
        }
    }

    fun startSave(action: PanelPendingAction, dropBlank: Boolean) {
        if (saving || isBusy) return
        val before = baseline
        val draft = before.copy(
            visualPrompt = trimmedPrompt,
            cameraAngle = trimmedCamera,
            characterNames = parsedCharacters,
            aspect = aspectDraft,
            lightingKey = lightingKeyDraft,
            accentColorHint = trimmedAccentHint,
            modelOverride = trimmedModelOverride,
            gutterTransition = effectiveGutterTransition,
            gutterHeightMultiplier = gutterMultiplierDraft,
            actionBeat = actionBeatDraft,
            eyeLine = eyeLineDraft,
            plannedStates = plannedDraft,
            effects = effectsDraft,
            occlusionRegions = editableOcclusions.toList(),
            bubbles = if (dropBlank) editableBubbles.filter { it.text.isNotBlank() } else editableBubbles.toList()
        )
        pendingBlankAction = null
        pendingStyleBubble = null
        saving = true
        scope.launch {
            try {
                saveError = null
                onSave(before, draft).getOrThrow()
                baseline = draft
                promptDraft = draft.visualPrompt
                cameraAngleDraft = draft.cameraAngle
                charactersDraft = draft.characterNames.joinToString(", ")
                aspectDraft = draft.aspect
                lightingKeyDraft = draft.lightingKey
                accentColorHintDraft = draft.accentColorHint
                modelOverrideDraft = draft.modelOverride
                gutterTransitionDraft = draft.gutterTransition ?: WebtoonGutterTransition.DEFAULT
                gutterMultiplierDraft = draft.gutterHeightMultiplier
                actionBeatDraft = draft.actionBeat
                eyeLineDraft = draft.eyeLine
                plannedDraft = draft.plannedStates
                editableBubbles.clear()
                editableBubbles.addAll(draft.bubbles)
                selectedBubbleIdx = selectedBubbleIdx.coerceAtMost((editableBubbles.size - 1).coerceAtLeast(0))
                dispatchPending(action, draft)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                saveError = failure.message?.take(120)?.takeIf { it.isNotBlank() } ?: "请核对分格版本后重试。"
            } finally {
                saving = false
            }
        }
    }

    // 重绘 / 换图 / 恢复 / 局部重绘 / 同步全话前先落盘当前气泡与景别，避免动作覆盖未保存编辑。
    fun requestSave(requested: PanelPendingAction) {
        val action = if (requested is PanelPendingAction.Regenerate && trimmedModelOverride != baseline.modelOverride) {
            requested.copy(withSelectedModel = true)
        } else requested
        if (saving || isBusy) return
        if (action != PanelPendingAction.Dismiss && !hasDraft) {
            dispatchPending(action, baseline)
            return
        }
        if (editableBubbles.any { it.text.isBlank() }) {
            pendingBlankAction = action
            return
        }
        startSave(action, dropBlank = false)
    }

    // 「用所选模型重抽」：先落盘包含 modelOverride 的草稿（await 成功后才 dispatch），再触发重抽。
    // 若保存失败，startSave 仅写入 saveError，不会执行 onRedrawWithModel / onRegenerate。
    fun requestRedrawWithModel() {
        if (saving || isBusy) return
        val trimmed = promptDraft.trim()
        val override = trimmed.takeIf { it.isNotBlank() && it != baseline.visualPrompt }
        requestSave(PanelPendingAction.Regenerate(override, withSelectedModel = true))
    }

    fun requestClose() {
        if (saving) return
        if (hasDraft) showDiscardConfirm = true else onDismiss()
    }

    var switchTarget by remember(panel.id) { mutableStateOf<String?>(null) }
    switchTarget?.let { target ->
        AlertDialog(onDismissRequest = { switchTarget = null }, title = { Text("切换分格前保存修改？") },
            text = { Text("保存后继续编辑所选分格，不会重新生图。") },
            confirmButton = { TextButton(onClick = {
                switchTarget = null
                requestSave(PanelPendingAction.Switch(target))
            }) { Text("保存并切换") } },
            dismissButton = { TextButton(onClick = { switchTarget = null }) { Text("继续编辑") } })
    }
    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        ComicReaderWorkspace(workspacePanels, repairNotes, panel.id, onSelect = { target ->
            if (!saving && !isBusy && target.id != panel.id) {
                if (hasDraft) switchTarget = target.id else onSelectPanel(target.id)
            }
        }) { wide ->
        val scroll = rememberScrollState()
        LaunchedEffect(panel.id) { scroll.scrollTo(0) }
        Surface(
            modifier = Modifier
                .fillMaxWidth(if (wide) 1f else 0.94f)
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
                    IconButton(onClick = { requestClose() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                Row(modifier = Modifier.padding(horizontal = 14.dp)) {
                    TextButton(enabled = !saving && bubbleUndo.isNotEmpty(), onClick = {
                        bubbleRedo.add(editableBubbles.toList())
                        val previous = bubbleUndo.removeAt(bubbleUndo.lastIndex)
                        editableBubbles.clear(); editableBubbles.addAll(previous)
                        selectedBubbleIdx = selectedBubbleIdx.coerceIn(0, (editableBubbles.size - 1).coerceAtLeast(0))
                    }) { Text("撤销气泡修改") }
                    TextButton(enabled = !saving && bubbleRedo.isNotEmpty(), onClick = {
                        bubbleUndo.add(editableBubbles.toList())
                        val next = bubbleRedo.removeAt(bubbleRedo.lastIndex)
                        editableBubbles.clear(); editableBubbles.addAll(next)
                        selectedBubbleIdx = selectedBubbleIdx.coerceIn(0, (editableBubbles.size - 1).coerceAtLeast(0))
                    }) { Text("重做") }
                }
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
                        onClick = { requestSave(PanelPendingAction.ReplaceImage) }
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
                            onClick = { requestSave(PanelPendingAction.OpenInpaint(0)) }
                        )
                        PanelActionChip(
                            label = "多方案抽卡",
                            enabled = !isBusy && !saving,
                            onClick = { requestSave(PanelPendingAction.OpenInpaint(1)) }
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
                        .heightIn(max = if (wide) 1200.dp else 460.dp)
                        .verticalScroll(scroll)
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

                    // 常显的单格模型快捷切换（与元数据区、重绘区共享 modelOverrideDraft）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("下次生图模型", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = if (trimmedModelOverride.isBlank()) "跟随全局默认" else formatModelOverrideBadge(trimmedModelOverride),
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(panel.imageProvenance(), color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                        PanelModelQuickChips(
                            modelOverride = modelOverrideDraft,
                            enabled = !isBusy && !saving,
                            onSelect = { modelOverrideDraft = it }
                        )
                        if (trimmedModelOverride != baseline.modelOverride) {
                            Text("模型已切换但尚未保存；点「用所选模型重抽」会先保存再出图。", color = HuangguoColors.WarningInk, fontSize = 11.sp)
                        }
                    }
                    if (panel.canConfirmReplacement && onConfirmReplacement != null) {
                        Text("请核对替换图与已保存的画面描述。确认后可单独送检。", color = HuangguoColors.WarningInk)
                        TextButton(onClick = onConfirmReplacement, enabled = !isBusy && !saving && !drawingChanged) {
                            Text("确认这张替换图符合描述，转为待检")
                        }
                    }
                    val recheck = panel.recheckResult
                    val rubricScores = recheck?.rubricScores.orEmpty()
                    val defectBoxes = recheck?.defectBoxes.orEmpty()
                    if (panel.qualityStatus != ComicQualityStatus.NOT_CHECKED || panel.failureReason.isNotBlank() ||
                        rubricScores.isNotEmpty() || defectBoxes.isNotEmpty() ||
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
                                        ComicQualityStatus.LOCAL_ONLY -> if (panel.recheckResult?.manualReviewRequired == true) {
                                            "仅本地 · 待人工复核 · ${panel.qualityScore} 分"
                                        } else {
                                            "本地基础校验 · ${panel.qualityScore} 分"
                                        }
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
                            if (rubricScores.isNotEmpty()) {
                                val sortedRubric = rubricScores.entries.sortedWith(
                                    compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key }
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    sortedRubric.forEach { (dimension, score) ->
                                        val (chipBg, chipInk) = when {
                                            score < 70 -> HuangguoColors.ErrorSoftBg to HuangguoColors.CrimsonHot
                                            score < 85 -> HuangguoColors.WarningSoftBg to HuangguoColors.WarningInk
                                            else -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
                                        }
                                        VisionMetaBadge(
                                            text = "$dimension $score",
                                            background = chipBg,
                                            contentColor = chipInk
                                        )
                                    }
                                }
                            }
                            if (defectBoxes.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "瑕疵定位（${defectBoxes.size} 处）",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        defectBoxes.forEach { box ->
                                            VisionMetaBadge(
                                                text = formatDefectBoxLabel(box),
                                                background = HuangguoColors.ErrorSoftBg,
                                                contentColor = HuangguoColors.CrimsonHot
                                            )
                                        }
                                    }
                                    if (onOpenInpaintOrCandidates != null && panel.imagePath.isNotBlank()) {
                                        TextButton(
                                            onClick = { requestSave(PanelPendingAction.OpenInpaint(0)) },
                                            enabled = !isBusy && !saving,
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = "带瑕疵上下文去局部重绘 →",
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = HuangguoColors.MangoGold
                                            )
                                        }
                                    }
                                }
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
                                    onClick = { requestSave(PanelPendingAction.Regenerate(repairSuggestion)) },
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
                        ComicEffectControls(artStyle, effectsDraft, fullPage || panel.drawnStyle != null) { effectsDraft = it }
                        InteractiveBubbleCanvas(
                            panel = panel.copy(effects = effectsDraft),
                            liveRender = wide,
                            fullPage = fullPage,
                            aspect = aspectDraft,
                            bubbles = editableBubbles,
                            selectedIndex = selectedBubbleIdx.coerceIn(0, (editableBubbles.size - 1).coerceAtLeast(0)),
                            dragTailMode = dragTailMode,
                            artStyle = artStyle,
                            verticalTextDefault = verticalTextDefault,
                            chapterPostProcess = chapterPostProcess,
                            typography = typography,
                            onToggleDragTailMode = { dragTailMode = it },
                            onSelectBubble = { selectedBubbleIdx = it },
                            onUpdateBubble = { idx, updated ->
                                if (idx in editableBubbles.indices) {
                                    checkpointBubbles(coalesceKey = "canvas_$idx")
                                    editableBubbles[idx] = updated
                                }
                            }
                        )
                    }

                    val historyPaths = remember(panel.historyImagePaths) {
                        panel.historyImagePaths.filter { it.isNotBlank() }.distinct()
                    }
                    if (historyPaths.isNotEmpty()) {
                        val activeComparePath = compareHistoryPath?.takeIf { it in historyPaths }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("历史成图 · 点击恢复可复用旧图（0 费用）", color = HuangguoColors.TextSecondary)
                            Text("${panel.imageProvenance()} · 历史项按入库存档顺序编号", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                            if (activeComparePath != null) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(HuangguoColors.InsetSurface)
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("当前成图", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = panel.imageProvenance() +
                                                (panel.qualityScore.takeIf { it > 0 }?.let { " · ${it}分" } ?: ""),
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ComicAsyncImage(
                                            model = resolveComicImageModel(panel.imagePath),
                                            contentDescription = "对比-当前成图",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(if (wide) 260.dp else 170.dp)
                                                .clickable(enabled = panel.imagePath.isNotBlank()) { previewImagePath = panel.imagePath }
                                        )
                                        TextButton(onClick = { previewImagePath = panel.imagePath }) { Text("放大", fontSize = 11.sp) }
                                    }
                                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                        val histIndex = historyPaths.indexOf(activeComparePath)
                                        val histLabel = if (histIndex >= 0) "所选历史图 · 第 ${histIndex + 1} 版" else "所选历史图"
                                        Text(histLabel, color = HuangguoColors.TextPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                        val histCandidate = panel.candidates.firstOrNull { it.imagePath == activeComparePath }
                                        Text(
                                            text = "历史模型未存档" +
                                                (histCandidate?.qualityScore?.takeIf { it > 0 }?.let { " · ${it}分" } ?: ""),
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ComicAsyncImage(
                                            model = resolveComicImageModel(activeComparePath),
                                            contentDescription = "对比-所选历史图",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(if (wide) 260.dp else 170.dp)
                                                .clickable { previewImagePath = activeComparePath }
                                        )
                                        TextButton(onClick = { previewImagePath = activeComparePath }) { Text("放大", fontSize = 11.sp) }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(onClick = { compareHistoryPath = null }) { Text("退出对比", fontSize = 12.sp) }
                                    TextButton(
                                        enabled = !isBusy && !saving,
                                        onClick = { requestSave(PanelPendingAction.RestoreImage(activeComparePath)) }
                                    ) { Text("恢复这张历史图", fontSize = 12.sp, color = HuangguoColors.MangoGold) }
                                }
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(historyPaths, key = { _, p -> p }) { idx, path ->
                                    val isCompared = activeComparePath == path
                                    val candidate = panel.candidates.firstOrNull { it.imagePath == path }
                                    val styleSnapshot = panel.historyStyles.getOrNull(panel.historyImagePaths.indexOf(path))
                                        ?: candidate?.drawnStyle
                                    Column(
                                        modifier = Modifier
                                            .width(150.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.InsetSurface)
                                            .border(
                                                1.dp,
                                                if (isCompared) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                                RoundedCornerShape(10.dp)
                                            )
                                            .padding(6.dp)
                                    ) {
                                        ComicAsyncImage(
                                            model = resolveComicImageModel(path),
                                            contentDescription = "历史成图",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier.fillMaxWidth().height(110.dp)
                                        )
                                        Text(
                                            text = "历史 ${idx + 1}" + (candidate?.qualityScore?.takeIf { it > 0 }?.let { " · ${it}分" } ?: ""),
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = styleSnapshot?.name?.takeIf { it.isNotBlank() }?.let { "风格 $it" }
                                                ?: "模型标签未单独存档",
                                            color = HuangguoColors.TextMuted,
                                            fontSize = 10.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                            TextButton(onClick = { compareHistoryPath = if (isCompared) null else path }) {
                                                Text(if (isCompared) "收起" else "对比", fontSize = 11.sp)
                                            }
                                            TextButton(
                                                enabled = !isBusy && !saving,
                                                onClick = { requestSave(PanelPendingAction.RestoreImage(path)) }
                                            ) { Text("恢复此图", fontSize = 11.sp) }
                                        }
                                    }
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
                                    checkpointBubbles(coalesceKey = "card_$idx")
                                    editableBubbles[idx] = updated
                                },
                                onDelete = {
                                    checkpointBubbles()
                                    editableBubbles.removeAt(idx)
                                    selectedBubbleIdx = selectedBubbleIdx.coerceAtMost((editableBubbles.size - 1).coerceAtLeast(0))
                                },
                                onApplyStyleToChapter = onApplyBubbleStyleToChapter?.let {
                                    { pendingStyleBubble = bubble }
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
                            checkpointBubbles()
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
                            if (trimmedModelOverride.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .padding(end = 6.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = formatModelOverrideBadge(trimmedModelOverride),
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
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
                                PanelSceneStates(parsedCharacters, plannedDraft, panel.observedStates, !saving && !isBusy) {
                                    plannedDraft = it
                                }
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

                                Text(
                                    text = "光影调性（影响生图与量化质检阈值）",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WarmSelectablePill(
                                        label = "未指定",
                                        selected = lightingKeyDraft == null,
                                        onClick = { lightingKeyDraft = null }
                                    )
                                    ComicLightingKey.entries.forEach { key ->
                                        WarmSelectablePill(
                                            label = key.label,
                                            selected = lightingKeyDraft == key,
                                            onClick = { lightingKeyDraft = key }
                                        )
                                    }
                                }

                                OutlinedTextField(
                                    value = accentColorHintDraft,
                                    onValueChange = { accentColorHintDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("点缀色提示（例如：冰青、绯红或 #62B1C7）") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                Text(
                                    text = "单格生图模型覆写（双模型分层）",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                PanelModelQuickChips(
                                    modelOverride = modelOverrideDraft,
                                    enabled = !isBusy && !saving,
                                    onSelect = { modelOverrideDraft = it }
                                )
                                OutlinedTextField(
                                    value = modelOverrideDraft,
                                    onValueChange = { modelOverrideDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("自定义模型 ID（留空跟随全局）") },
                                    placeholder = { Text("例如 $MODEL_OVERRIDE_SUNBURST") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                Text(
                                    text = "格间转场留白带（条漫预演与导出）",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WebtoonGutterTransition.entries.forEach { trans ->
                                        WarmSelectablePill(
                                            label = trans.shortBadge.ifBlank { trans.label },
                                            selected = gutterTransitionDraft == trans,
                                            onClick = { gutterTransitionDraft = trans }
                                        )
                                    }
                                }
                                Text(
                                    text = "格间留白高度倍率",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(0.5f, 0.75f, 1.0f, 1.5f, 2.0f, 3.0f).forEach { mult ->
                                        WarmSelectablePill(
                                            label = "${mult}x",
                                            selected = kotlin.math.abs(gutterMultiplierDraft - mult) < 0.05f,
                                            onClick = { gutterMultiplierDraft = mult }
                                        )
                                    }
                                }

                                Text(
                                    text = "动作相位（Action Beat）",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WebtoonActionBeat.entries.forEach { beat ->
                                        WarmSelectablePill(
                                            label = beat.shortBadge.ifBlank { beat.label },
                                            selected = actionBeatDraft == beat,
                                            onClick = { actionBeatDraft = beat }
                                        )
                                    }
                                }

                                Text(
                                    text = "视线方向（Eye Line）",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    WebtoonEyeLine.entries.forEach { eye ->
                                        WarmSelectablePill(
                                            label = eye.shortBadge.ifBlank { eye.label },
                                            selected = eyeLineDraft == eye,
                                            onClick = { eyeLineDraft = eye }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 折叠区：圣光 / 水雾 / 马赛克遮挡层编辑（0 费用即时渲染生效）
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
                                .clickable { showOcclusionSection = !showOcclusionSection }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "遮挡特效层（圣光 / 水雾 / 马赛克 · ${editableOcclusions.size} 处）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showOcclusionSection) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        AnimatedVisibility(visible = showOcclusionSection) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        ComicOcclusionStyle.LIGHT_BEAM to "＋ 添加圣光",
                                        ComicOcclusionStyle.STEAM_MIST to "＋ 添加水雾",
                                        ComicOcclusionStyle.MOSAIC to "＋ 添加马赛克"
                                    ).forEach { (style, label) ->
                                        WarmSelectablePill(
                                            label = label,
                                            selected = false,
                                            onClick = {
                                                editableOcclusions.add(
                                                    ComicOcclusionRegion(
                                                        left = 0.25f,
                                                        top = 0.35f,
                                                        right = 0.75f,
                                                        bottom = 0.65f,
                                                        style = style,
                                                        intensity = 0.82f
                                                    )
                                                )
                                            }
                                        )
                                    }
                                    if (editableOcclusions.isNotEmpty()) {
                                        TextButton(onClick = { editableOcclusions.clear() }) {
                                            Text("清空全部", color = HuangguoColors.CrimsonHot, fontSize = 11.5.sp)
                                        }
                                    }
                                }
                                editableOcclusions.forEachIndexed { oIdx, region ->
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(HuangguoColors.ObsidianBg)
                                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                                            .padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "遮挡 #${oIdx + 1} · ${region.style.label}（强度 ${(region.intensity * 100).toInt()}%）",
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            TextButton(onClick = { editableOcclusions.removeAt(oIdx) }) {
                                                Text("删除", color = HuangguoColors.CrimsonHot, fontSize = 11.sp)
                                            }
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            listOf(
                                                ComicOcclusionStyle.LIGHT_BEAM,
                                                ComicOcclusionStyle.STEAM_MIST,
                                                ComicOcclusionStyle.MOSAIC
                                            ).forEach { st ->
                                                WarmSelectablePill(
                                                    label = st.label,
                                                    selected = region.style == st,
                                                    onClick = { editableOcclusions[oIdx] = region.copy(style = st) }
                                                )
                                            }
                                        }
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            listOf(
                                                "上部" to (0.18f to 0.44f),
                                                "居中" to (0.35f to 0.65f),
                                                "下部" to (0.56f to 0.86f)
                                            ).forEach { (posLabel, yRange) ->
                                                val isMatch = kotlin.math.abs(region.top - yRange.first) < 0.04f &&
                                                    kotlin.math.abs(region.bottom - yRange.second) < 0.04f
                                                WarmSelectablePill(
                                                    label = posLabel,
                                                    selected = isMatch,
                                                    onClick = {
                                                        editableOcclusions[oIdx] = region.copy(
                                                            top = yRange.first,
                                                            bottom = yRange.second
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                        Slider(
                                            value = region.intensity.coerceIn(0.2f, 1.0f),
                                            onValueChange = {
                                                editableOcclusions[oIdx] = region.copy(intensity = it.coerceIn(0.2f, 1.0f))
                                            },
                                            valueRange = 0.2f..1.0f,
                                            colors = warmPaperSliderColors()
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
                                Text("重抽模型选择", color = HuangguoColors.TextMuted, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                PanelModelQuickChips(
                                    modelOverride = modelOverrideDraft,
                                    enabled = !isBusy && !saving,
                                    onSelect = { modelOverrideDraft = it }
                                )
                                Text(
                                    text = "当前已保存模型：${if (baseline.modelOverride.isBlank()) "跟随默认" else formatModelOverrideBadge(baseline.modelOverride)} · 将使用：${if (trimmedModelOverride.isBlank()) "跟随默认" else formatModelOverrideBadge(trimmedModelOverride)}",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp
                                )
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
                                if (saveError != null) {
                                    Text(
                                        text = "保存失败，未触发重抽：$saveError",
                                        color = HuangguoColors.CrimsonHot,
                                        fontSize = 11.5.sp
                                    )
                                }
                                Button(
                                    onClick = {
                                        val trimmed = promptDraft.trim()
                                        val override = trimmed.takeIf { it.isNotBlank() && it != baseline.visualPrompt }
                                        requestSave(PanelPendingAction.Regenerate(override))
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
                                Button(
                                    onClick = { requestRedrawWithModel() },
                                    enabled = !isBusy && !saving,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.MangoGold,
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (saving) "正在保存模型…" else "用所选模型重抽",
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
                    TextButton(onClick = { requestClose() }) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = { requestSave(PanelPendingAction.Dismiss) },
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
    }

    previewImagePath?.let { path ->
        PanelHistoryImageLightbox(path = path, onClose = { previewImagePath = null })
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
    pendingBlankAction?.let { action ->
        val blankCount = editableBubbles.count { it.text.isBlank() }
        AlertDialog(
            onDismissRequest = { pendingBlankAction = null },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "有 $blankCount 个空白气泡尚未填写",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "空白气泡不会静默丢弃：请返回填写，或明确选择保留或丢弃后再保存。",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = { startSave(action, dropBlank = true) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text(text = "丢弃空白气泡并保存", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { pendingBlankAction = null }) {
                        Text(text = "返回填写", color = HuangguoColors.TextSecondary)
                    }
                    TextButton(onClick = { startSave(action, dropBlank = false) }) {
                        Text(text = "保留空白气泡并保存", color = HuangguoColors.MangoGold)
                    }
                }
            }
        )
    }
    pendingStyleBubble?.let { bubble ->
        AlertDialog(
            onDismissRequest = { pendingStyleBubble = null },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "字号样式同步全话？",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将先保存当前分格的气泡与镜头修改，再把该气泡的字号、排版方向和描边文字样式同步到本话同类气泡，并重排整话页面。",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingStyleBubble = null
                        requestSave(PanelPendingAction.ApplyStyle(bubble.id))
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    )
                ) {
                    Text(text = "保存并同步全话", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingStyleBubble = null }) {
                    Text(text = "取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
    if (showDiscardConfirm) {
        AlertDialog(
            onDismissRequest = { showDiscardConfirm = false },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "放弃未保存的修改？",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "当前分格的气泡与镜头、角色、画幅修改尚未保存，关闭后将全部丢失。",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDiscardConfirm = false
                        onDismiss()
                    },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text(text = "放弃修改并关闭", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardConfirm = false }) {
                    Text(text = "继续编辑", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

private const val MODEL_OVERRIDE_SUNBURST = "gpt-image-2.6-sunburst"
private const val MODEL_OVERRIDE_FLASH = "agnes-image-2.5-flash"

private fun formatModelOverrideBadge(raw: String): String = when (raw) {
    MODEL_OVERRIDE_SUNBURST -> "Sunburst"
    MODEL_OVERRIDE_FLASH -> "Agnes Flash"
    else -> if (raw.length > 16) "${raw.take(16)}…" else raw
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PanelModelQuickChips(
    modelOverride: String,
    enabled: Boolean,
    onSelect: (String) -> Unit
) {
    val current = modelOverride.trim()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        listOf(
            "" to "跟随默认",
            MODEL_OVERRIDE_SUNBURST to "Sunburst",
            MODEL_OVERRIDE_FLASH to "Agnes Flash"
        ).forEach { (id, label) ->
            PanelModelPill(label = label, selected = current == id, enabled = enabled, onClick = { onSelect(id) })
        }
        if (current.isNotBlank() && current != MODEL_OVERRIDE_SUNBURST && current != MODEL_OVERRIDE_FLASH) {
            PanelModelPill(label = formatModelOverrideBadge(current), selected = true, enabled = enabled, onClick = { onSelect(current) })
        }
    }
}

@Composable
private fun PanelModelPill(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.InsetSurface)
            .border(
                1.dp,
                if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                RoundedCornerShape(999.dp)
            )
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else if (enabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun PanelHistoryImageLightbox(path: String, onClose: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .clip(RoundedCornerShape(16.dp))
                .background(HuangguoColors.ObsidianBg)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("点按放大查看", color = HuangguoColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = onClose) { Text("关闭") }
            }
            ComicAsyncImage(
                model = resolveComicImageModel(path),
                contentDescription = "历史成图大图",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 260.dp, max = 560.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black)
            )
        }
    }
}

private fun formatDefectBoxLabel(box: VisionDefectBox): String {
    val label = box.label.trim().ifBlank { "瑕疵" }
    val rawX = box.x.takeIf { it.isFinite() } ?: 0f
    val rawY = box.y.takeIf { it.isFinite() } ?: 0f
    val rawW = box.width.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    val rawH = box.height.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    val normalized = rawX <= 1.01f && rawY <= 1.01f && rawW <= 1.01f && rawH <= 1.01f
    val scale = if (normalized) 100f else 1f
    val cx = ((rawX + rawW / 2f) * scale).toInt().coerceIn(0, 100)
    val cy = ((rawY + rawH / 2f) * scale).toInt().coerceIn(0, 100)
    return "瑕疵框: $label ($cx%,$cy%)"
}

@Composable
private fun VisionMetaBadge(
    text: String,
    background: Color,
    contentColor: Color
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .border(1.dp, contentColor.copy(alpha = 0.25f), RoundedCornerShape(999.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private enum class PanelStructureAction(val label: String) {
    SPLIT("拆分此格"), MERGE("合并下一格")
}

/** 保存成功后要继续执行的分格动作：保证气泡与景别先落盘，再触发重绘、换图、局部重绘或全话同步。 */
private sealed interface PanelPendingAction {
    object Dismiss : PanelPendingAction
    data class Switch(val id: String) : PanelPendingAction
    object ReplaceImage : PanelPendingAction
    data class Regenerate(val promptOverride: String?, val withSelectedModel: Boolean = false) : PanelPendingAction
    data class ApplyStyle(val bubbleId: String) : PanelPendingAction
    data class RestoreImage(val path: String) : PanelPendingAction
    data class OpenInpaint(val initialTab: Int) : PanelPendingAction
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
