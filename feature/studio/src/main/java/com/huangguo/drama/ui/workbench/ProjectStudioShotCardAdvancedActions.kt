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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
}
