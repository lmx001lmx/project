package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShotAdvancedActionsAndDrawersSection(
    shot: StoryboardShot,
    shots: List<StoryboardShot>,
    fullIndex: Int,
    selectedEpisodeId: String,
    busyShotActions: Set<String>,
    lockedShotIds: Set<String>,
    shotReviewNotes: List<ShotReviewNote>,
    unresolvedShotNotes: List<ShotReviewNote>,
    compiledPromptsByShot: Map<String, CompiledPromptPreview>,
    activeMode: ShotImageMode = ShotImageMode.TEXT_TO_IMAGE,
    modelLabel: String?,
    isBusy: Boolean,
    hasKeyframe: Boolean = false,
    wave8MultiSelectMode: Boolean,
    wave8Selection: Wave8StoryboardSelectionState,
    onToggleWave8SelectShot: (String) -> Unit,
    wave8Busy: Boolean,
    onWave8BusyChange: (Boolean) -> Unit,
    wave8Actions: StudioWave8Actions,
    expandedPromptShotId: String?,
    onToggleExpandedPrompt: (String) -> Unit,
    expandedReviewShotId: String?,
    onToggleExpandedReview: (String) -> Unit,
    reviewNoteTagDraft: ReviewIssueTag,
    onReviewNoteTagDraftChange: (ReviewIssueTag) -> Unit,
    reviewNoteCommentDraft: String,
    onReviewNoteCommentDraftChange: (String) -> Unit,
    onDuplicateShot: (shotId: String) -> Unit,
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit,
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit,
    onDeleteReviewNote: (noteId: String) -> Unit,
    onPreviewShot: (shotId: String, shotNumber: Int, imagePath: String) -> Unit,
    onGenerateKeyframe: (String) -> Unit,
    onEditShot: (StoryboardShot) -> Unit,
    onPickLocalImage: ((StoryboardShot) -> Unit)? = null,
    onDeleteShot: (String) -> Unit,
    onCopyCompiledPrompt: (AnnotatedString, String) -> Unit,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope
) {
    val dupBusy = "dup:${shot.id}" in busyShotActions
    val promptPreviewBusy = "prompt_preview:${shot.id}" in busyShotActions
    var showRepairDialog by remember(shot.id) { mutableStateOf(false) }
    var repairingRegion by remember(shot.id) { mutableStateOf(false) }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (wave8MultiSelectMode) {
            ChipButton(
                label = if (wave8Selection.isSelected(shot.id)) "已选中" else "勾选",
                selected = wave8Selection.isSelected(shot.id)
            ) {
                onToggleWave8SelectShot(shot.id)
            }
        }
        if (onPickLocalImage != null) {
            ChipButton(
                label = if (hasKeyframe) "换本地图" else "加本地图",
                selected = false,
                enabled = !isBusy && !wave8Busy && shot.id !in lockedShotIds
            ) {
                onPickLocalImage(shot)
            }
        }
        if (hasKeyframe && wave8Actions.onRepairShotRegion != null) {
            ChipButton(
                label = if (repairingRegion) "修图中..." else "局部修图",
                selected = false,
                enabled = !isBusy && !wave8Busy && !repairingRegion && shot.id !in lockedShotIds
            ) {
                showRepairDialog = true
            }
        }
        ChipButton(
            label = if (dupBusy) "克隆中..." else "克隆分镜",
            selected = false,
            enabled = !dupBusy
        ) {
            onDuplicateShot(shot.id)
        }
        Wave8ShotCardActionRow(
            shotId = shot.id,
            canSplit = shot.id !in lockedShotIds,
            canMergeNext = fullIndex in 0 until shots.lastIndex &&
                shot.id !in lockedShotIds &&
                shots[fullIndex + 1].id !in lockedShotIds,
            onSplitShot = { id ->
                scope.launch {
                    onWave8BusyChange(true)
                    try {
                        wave8Actions.onSplitShot(id)
                            .onSuccess { onStatusMessage("分镜已拆分为 2 个镜头") }
                            .onFailure { onStatusMessage("拆分失败：${it.message ?: "未知错误"}") }
                    } finally {
                        onWave8BusyChange(false)
                    }
                }
            },
            onMergeWithNext = { id ->
                val nextShot = shots.getOrNull(fullIndex + 1)
                if (nextShot != null) {
                    scope.launch {
                        onWave8BusyChange(true)
                        try {
                            wave8Actions.onMergeWithNextShot(id, nextShot.id)
                                .onSuccess { onStatusMessage("已与下一分镜合并") }
                                .onFailure { onStatusMessage("合并失败：${it.message ?: "未知错误"}") }
                        } finally {
                            onWave8BusyChange(false)
                        }
                    }
                }
            },
            onOpenAiRewrite = { id -> wave8Actions.onOpenSingleShotRewrite(id) },
            isBusy = wave8Busy
        )
        ChipButton(
            label = when {
                promptPreviewBusy -> "编译中..."
                activeMode == ShotImageMode.IMAGE_TO_IMAGE -> "图生图 · 编辑图与提示词"
                else -> "文生图 · 编辑提示词"
            },
            selected = expandedPromptShotId == shot.id,
            enabled = !promptPreviewBusy
        ) {
            onToggleExpandedPrompt(shot.id)
        }
        ChipButton(
            label = when {
                expandedReviewShotId == shot.id -> "收起批注"
                shotReviewNotes.isNotEmpty() -> "批注 (${shotReviewNotes.size})"
                else -> "批注"
            },
            selected = expandedReviewShotId == shot.id || unresolvedShotNotes.isNotEmpty()
        ) {
            onToggleExpandedReview(shot.id)
        }
    }

    if (expandedReviewShotId == shot.id) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "导演审片批注（${shotReviewNotes.size} 条）",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
            shotReviewNotes.forEach { note ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 6.dp)) {
                        Text(
                            text = "${note.tag.label}${if (note.resolved) " · 已解决" else " · 待返修"}",
                            color = if (note.resolved) HuangguoColors.EmeraldDone else HuangguoColors.ErrorInk,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = note.comment,
                            color = HuangguoColors.TextPrimary,
                            fontSize = 11.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ChipButton(
                            label = if (note.resolved) "重开" else "已解决",
                            selected = note.resolved
                        ) {
                            onToggleReviewNoteResolved(note.id, !note.resolved)
                        }
                        ChipButton(
                            label = "删除",
                            selected = false
                        ) {
                            onDeleteReviewNote(note.id)
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ReviewIssueTag.entries.forEach { tag ->
                    ChipButton(
                        label = tag.label,
                        selected = reviewNoteTagDraft == tag
                    ) {
                        onReviewNoteTagDraftChange(tag)
                    }
                }
            }
            OutlinedTextField(
                value = reviewNoteCommentDraft,
                onValueChange = onReviewNoteCommentDraftChange,
                label = { Text("批注意见") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                ChipButton(
                    label = "保存批注",
                    selected = true
                ) {
                    val body = reviewNoteCommentDraft.trim().ifBlank { reviewNoteTagDraft.label }
                    onAddReviewNote(shot.id, reviewNoteTagDraft, body)
                    onReviewNoteCommentDraftChange("")
                }
            }
        }
    }

    if (expandedPromptShotId == shot.id) {
        val compiled = compiledPromptsByShot[shot.id]
        val previousShot = shots.getOrNull(fullIndex - 1)?.takeIf { it.episodeId == shot.episodeId }
        var previousKeyframePath by remember(shot.id, previousShot?.id, previousShot?.keyframeLocalPath) {
            mutableStateOf<String?>(null)
        }
        LaunchedEffect(shot.id, previousShot?.id, previousShot?.keyframeLocalPath) {
            val candidate = previousShot?.keyframeLocalPath.orEmpty()
            previousKeyframePath = if (candidate.isBlank()) null else withContext(Dispatchers.IO) {
                candidate.takeIf { File(it).isFile }
            }
        }
        if (!promptPreviewBusy && compiled != null) {
            val ids = shots.filter { it.episodeId == selectedEpisodeId }.mapTo(linkedSetOf()) { it.id }
            ShotImageEditorDialog(
                preview = compiled,
                readOnly = shot != compiled.shot || shot.id in lockedShotIds || isBusy || wave8Busy,
                hasKeyframe = hasKeyframe,
                previousShotIndex = previousShot?.shotIndex,
                previousShotKeyframePath = previousKeyframePath,
                onSave = wave8Actions.onSaveShotImage,
                chapter = ChapterPromptTarget(selectedEpisodeId, ids, ids.intersect(lockedShotIds)),
                chapterIdle = shot.id in ids && busyShotActions.none { it.substringAfter(':') in ids },
                onSetChapterPrompt = wave8Actions.onSetChapterImagePrompt,
                loadChapterModes = wave8Actions.shotModels?.loadChapterModes,
                onCopy = { onCopyCompiledPrompt(AnnotatedString(it), "已复制镜 #${shot.shotIndex} 最终提示词") },
                onDismiss = { onToggleExpandedPrompt(shot.id) },
                onSaved = { generate, savedMode ->
                    onToggleExpandedPrompt(shot.id)
                    if (generate) onGenerateKeyframe(shot.id)
                    else onStatusMessage("已保存镜 #${shot.shotIndex} 的${savedMode.label}设置")
                }
            )
        } else if (!promptPreviewBusy) {
            Text("未能加载本镜设置，请收起后重试", color = HuangguoColors.WarningInk, fontSize = 12.sp)
        }
    }

    // Bottom Primary Action Row
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasKeyframe) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SuccessSoftBg)
                    .clickable { onPreviewShot(shot.id, shot.shotIndex, shot.keyframeLocalPath) }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = HuangguoColors.EmeraldDone, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(3.dp))
                Text("预览", color = HuangguoColors.EmeraldDone, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Row(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isBusy) HuangguoColors.SurfaceElevated else HuangguoColors.AccentSoftBg)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                .clickable(enabled = !isBusy && modelLabel != null && shot.id !in lockedShotIds) { onGenerateKeyframe(shot.id) }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (isBusy) {
                CircularProgressIndicator(color = HuangguoColors.MangoGold, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("生成中...", color = HuangguoColors.MangoGold, fontSize = 12.sp)
            } else {
                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = when {
                        shot.id in lockedShotIds -> "解锁后生成"
                        modelLabel == null -> "请检查绘图模型"
                        hasKeyframe -> "用 $modelLabel ${activeMode.label}重绘"
                        else -> "用 $modelLabel ${activeMode.label}"
                    },
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Text(
            text = "编辑",
            color = HuangguoColors.TextSecondary,
            fontSize = 12.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceElevated)
                .clickable { onEditShot(shot) }
                .padding(horizontal = 10.dp, vertical = 7.dp)
        )
        StudioDeleteButton(shot.id, "分镜", "镜 #${shot.shotIndex}", onDeleteShot)
    }

    if (showRepairDialog && wave8Actions.onRepairShotRegion != null) {
        ShotRegionRepairDialog(
            shotIndex = shot.shotIndex,
            busy = repairingRegion,
            onDismiss = { if (!repairingRegion) showRepairDialog = false },
            onConfirm = { instruction, denoise ->
                showRepairDialog = false
                repairingRegion = true
                onWave8BusyChange(true)
                scope.launch {
                    try {
                        wave8Actions.onRepairShotRegion.invoke(shot.id, instruction, denoise).fold(
                            onSuccess = { onStatusMessage("镜 #${shot.shotIndex} 局部修图已完成") },
                            onFailure = { onStatusMessage("镜 #${shot.shotIndex} 局部修图失败：${it.message ?: "未知错误"}") }
                        )
                    } finally {
                        repairingRegion = false
                        onWave8BusyChange(false)
                    }
                }
            }
        )
    }
}

private val TOPTOON_REPAIR_PRESETS = listOf(
    "修手/指节" to "修正人物手部结构与手指粘连问题，保持五指自然纤细，其余构图、人物五官、服装和光影完全不变",
    "修脸/眼神" to "精修人物面部五官与眼眸水光微表情，眼神更具情绪张力，保持构图、姿势与整体光影不变",
    "绯红/微汗" to "增强人物双颊绯红、锁骨红晕与肌肤微汗高光质感，其余构图、五官和动作完全不变",
    "清噪点/线稿" to "清理画面局部杂乱线稿、穿模瑕疵与色块噪点，提升韩漫厚涂线条清晰度，保持原构图与人物一致"
)

@Composable
private fun ShotRegionRepairDialog(
    shotIndex: Int,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (instruction: String, denoise: Float) -> Unit
) {
    var instruction by remember { mutableStateOf(TOPTOON_REPAIR_PRESETS.first().second) }
    var denoise by remember { mutableStateOf(0.55f) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("镜 #$shotIndex · 局部重绘 / 快捷修图", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("基于当前成图定向微调，保留原有构图、光影与人物特征。", fontSize = 12.sp, color = HuangguoColors.TextSecondary)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TOPTOON_REPAIR_PRESETS.forEach { (label, prompt) ->
                        ChipButton(label, instruction == prompt, !busy) {
                            instruction = prompt
                        }
                    }
                }
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    label = { Text("局部修图指令") },
                    minLines = 3,
                    maxLines = 5,
                    readOnly = busy,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("重绘幅度 (Denoise)", Modifier.weight(1f), fontSize = 12.sp, color = HuangguoColors.TextPrimary)
                    Text(String.format(Locale.US, "%.2f", denoise), fontSize = 12.sp, color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("轻修 0.42" to 0.42f, "标准 0.55" to 0.55f, "强修 0.72" to 0.72f).forEach { (label, v) ->
                        ChipButton(label, kotlin.math.abs(denoise - v) < 0.02f, !busy) { denoise = v }
                    }
                }
                Slider(
                    value = denoise,
                    onValueChange = { denoise = (it * 20f).roundToInt() / 20f },
                    valueRange = 0.25f..0.85f,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && instruction.isNotBlank(),
                onClick = { onConfirm(instruction.trim(), denoise) }
            ) {
                Text("开始局部修图")
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        }
    )
}
