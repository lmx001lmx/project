package com.huangguo.drama.ui.workbench

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import com.huangguo.drama.domain.model.NormalizedMaskBox
import com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import java.io.FileOutputStream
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
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.WardrobeDishevelment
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
    var refiningFace by remember(shot.id) { mutableStateOf(false) }
    var drawingCandidates by remember(shot.id) { mutableStateOf(false) }
    var showSavePoseDialog by remember(shot.id) { mutableStateOf(false) }
    var showPosePickerDialog by remember(shot.id) { mutableStateOf(false) }
    var poseBusy by remember(shot.id) { mutableStateOf(false) }
    var showSlowMotionDialog by remember(shot.id) { mutableStateOf(false) }
    var expandingSlowMotion by remember(shot.id) { mutableStateOf(false) }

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
        if (hasKeyframe && wave8Actions.onRefineShotFace != null) {
            ChipButton(
                label = if (refiningFace) "修脸中..." else "一键修脸",
                selected = false,
                enabled = !isBusy && !wave8Busy && !refiningFace && shot.id !in lockedShotIds
            ) {
                refiningFace = true
                onWave8BusyChange(true)
                scope.launch {
                    try {
                        wave8Actions.onRefineShotFace.invoke(shot.id).fold(
                            onSuccess = { onStatusMessage("镜 #${shot.shotIndex} 人脸与眼神精修完成（旧图已存入历史可回退）") },
                            onFailure = { err -> onStatusMessage("镜 #${shot.shotIndex} 修脸失败：${err.message ?: "未知错误"}") }
                        )
                    } finally {
                        refiningFace = false
                        onWave8BusyChange(false)
                    }
                }
            }
        }
        if (hasKeyframe && wave8Actions.onSavePoseTemplate != null) {
            ChipButton(
                label = "藏姿势",
                selected = false,
                enabled = !isBusy && !wave8Busy && !poseBusy
            ) { showSavePoseDialog = true }
        }
        if (wave8Actions.onApplyPoseTemplate != null && wave8Actions.onLoadPoseTemplates != null) {
            ChipButton(
                label = "姿势库",
                selected = false,
                enabled = !isBusy && !wave8Busy && !poseBusy && shot.id !in lockedShotIds
            ) { showPosePickerDialog = true }
        }
        if (wave8Actions.onGenerateShotCandidates != null) {
            listOf(2, 4).forEach { count ->
                ChipButton(
                    label = if (drawingCandidates) "连抽中..." else "连抽$count",
                    selected = false,
                    enabled = !isBusy && !wave8Busy && !drawingCandidates && modelLabel != null && shot.id !in lockedShotIds
                ) {
                    drawingCandidates = true
                    onWave8BusyChange(true)
                    scope.launch {
                        try {
                            wave8Actions.onGenerateShotCandidates.invoke(shot.id, count).fold(
                                onSuccess = { n -> onStatusMessage("镜 #${shot.shotIndex} 已连抽 $n 张候选图，点开「编辑图与提示词」即可并排挑选") },
                                onFailure = { err -> onStatusMessage("镜 #${shot.shotIndex} 连抽失败：${err.message ?: "未知错误"}") }
                            )
                        } finally {
                            drawingCandidates = false
                            onWave8BusyChange(false)
                        }
                    }
                }
            }
        }
        if (wave8Actions.onExpandShotToSlowMotion != null) {
            ChipButton(
                label = if (expandingSlowMotion) "扩镜中..." else "慢放扩镜",
                selected = false,
                enabled = !isBusy && !wave8Busy && !expandingSlowMotion && shot.id !in lockedShotIds
            ) {
                showSlowMotionDialog = true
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
            onSplitShot = splitHandler@{ id ->
                if (wave8Busy) return@splitHandler
                onWave8BusyChange(true)
                scope.launch {
                    try {
                        wave8Actions.onSplitShot(id)
                            .onSuccess { onStatusMessage("分镜已拆分为 2 个镜头") }
                            .onFailure { onStatusMessage("拆分失败：${it.message ?: "未知错误"}") }
                    } finally {
                        onWave8BusyChange(false)
                    }
                }
            },
            onMergeWithNext = mergeHandler@{ id ->
                if (wave8Busy) return@mergeHandler
                val nextShot = shots.getOrNull(fullIndex + 1)
                if (nextShot != null) {
                    onWave8BusyChange(true)
                    scope.launch {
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
        var previousShotSettings by remember(shot.id, previousShot?.id) {
            mutableStateOf<ShotImageSettings?>(null)
        }
        LaunchedEffect(shot.id, previousShot?.id) {
            previousShotSettings = if (previousShot != null) {
                wave8Actions.shotModels?.loadChapterDirections?.invoke(selectedEpisodeId)?.getOrNull()?.get(previousShot.id)
            } else null
        }
        val previousShotSeed = previousShotSettings?.seed
        if (!promptPreviewBusy && compiled != null) {
            val ids = shots.filter { it.episodeId == selectedEpisodeId }.mapTo(linkedSetOf()) { it.id }
            ShotImageEditorDialog(
                preview = compiled,
                readOnly = shot != compiled.shot || shot.id in lockedShotIds || isBusy || wave8Busy,
                hasKeyframe = hasKeyframe,
                previousShotIndex = previousShot?.shotIndex,
                previousShotKeyframePath = previousKeyframePath,
                previousShotSeed = previousShotSeed,
                previousShotSettings = previousShotSettings,
                onGenerateCandidates = wave8Actions.onGenerateShotCandidates?.let { draw ->
                    { count ->
                        draw(shot.id, count).onSuccess { n ->
                            onStatusMessage("镜 #${shot.shotIndex} 已连抽 $n 张候选图，下方历史条已更新")
                        }.onFailure { err ->
                            onStatusMessage("镜 #${shot.shotIndex} 连抽失败：${err.message ?: "未知错误"}")
                        }
                    }
                },
                onRestoreVersion = wave8Actions.onRestoreKeyframeVersion?.let { restore ->
                    { historyPath ->
                        restore(shot.id, historyPath).onSuccess {
                            onStatusMessage("镜 #${shot.shotIndex} 已回退到所选历史成图")
                        }.onFailure { err ->
                            onStatusMessage("历史成图回退失败：${err.message ?: "未知错误"}")
                        }.map { Unit }
                    }
                },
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

    if (showSavePoseDialog && wave8Actions.onSavePoseTemplate != null) {
        SavePoseTemplateDialog(
            shotIndex = shot.shotIndex,
            busy = poseBusy,
            onDismiss = { showSavePoseDialog = false },
            onConfirm = { tplName, tplTag ->
                poseBusy = true
                scope.launch {
                    try {
                        wave8Actions.onSavePoseTemplate.invoke(shot.id, tplName, tplTag).fold(
                            onSuccess = { saved ->
                                showSavePoseDialog = false
                                onStatusMessage("已收藏姿势模板「${saved.name}」（${saved.categoryTag}）")
                            },
                            onFailure = { err ->
                                onStatusMessage("收藏姿势模板失败：${err.message ?: "未知错误"}")
                            }
                        )
                    } finally {
                        poseBusy = false
                    }
                }
            }
        )
    }
    if (showSlowMotionDialog && wave8Actions.onExpandShotToSlowMotion != null) {
        var selectedBeatCount by remember(shot.id) { mutableStateOf(4) }
        AlertDialog(
            onDismissRequest = { if (!expandingSlowMotion) showSlowMotionDialog = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = {
                Text(
                    text = "镜 #${shot.shotIndex} · 慢动作微镜头扩镜",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "将本镜拆解为连续慢放组镜（眼神定格 → 局部细节特写 → 呼吸微表情 → 张力定格），并自动开启后续镜的链式接续。",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(3, 4, 5).forEach { count ->
                            ChipButton(
                                label = "扩为 $count 格",
                                selected = selectedBeatCount == count,
                                enabled = !expandingSlowMotion
                            ) { selectedBeatCount = count }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !expandingSlowMotion,
                    onClick = {
                        expandingSlowMotion = true
                        onWave8BusyChange(true)
                        scope.launch {
                            try {
                                wave8Actions.onExpandShotToSlowMotion.invoke(shot.id, selectedBeatCount).fold(
                                    onSuccess = { n ->
                                        showSlowMotionDialog = false
                                        onStatusMessage("镜 #${shot.shotIndex} 已扩写为 $n 格慢动作微镜头（已自动开启链式接续）")
                                    },
                                    onFailure = { err ->
                                        onStatusMessage("慢动作扩镜失败：${err.message ?: "未知错误"}")
                                    }
                                )
                            } finally {
                                expandingSlowMotion = false
                                onWave8BusyChange(false)
                            }
                        }
                    }
                ) {
                    Text(if (expandingSlowMotion) "生成中..." else "开始扩镜", color = HuangguoColors.MangoGold)
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !expandingSlowMotion,
                    onClick = { showSlowMotionDialog = false }
                ) {
                    Text("取消", color = HuangguoColors.TextMuted)
                }
            }
        )
    }
    if (showPosePickerDialog && wave8Actions.onLoadPoseTemplates != null && wave8Actions.onApplyPoseTemplate != null) {
        WebtoonPoseTemplatePickerDialog(
            shotIndex = shot.shotIndex,
            loadTemplates = wave8Actions.onLoadPoseTemplates,
            busy = poseBusy,
            onDismiss = { showPosePickerDialog = false },
            onApplyTemplate = { tpl ->
                poseBusy = true
                onWave8BusyChange(true)
                scope.launch {
                    try {
                        wave8Actions.onApplyPoseTemplate.invoke(shot.id, tpl.id).fold(
                            onSuccess = { msg ->
                                showPosePickerDialog = false
                                onStatusMessage(msg)
                            },
                            onFailure = { err ->
                                onStatusMessage("套用姿势模板失败：${err.message ?: "未知错误"}")
                            }
                        )
                    } finally {
                        poseBusy = false
                        onWave8BusyChange(false)
                    }
                }
            },
            onDeleteTemplate = wave8Actions.onDeletePoseTemplate?.let { deleter ->
                { tpl ->
                    scope.launch {
                        deleter(tpl.id).onSuccess { onStatusMessage("已删除姿势模板「${tpl.name}」") }
                    }
                }
            },
            onApplyTemplateWithPreprocessor = wave8Actions.onApplyPoseTemplateWithPreprocessor?.let { applier ->
                { tpl, prep ->
                    poseBusy = true
                    onWave8BusyChange(true)
                    scope.launch {
                        try {
                            applier(shot.id, tpl.id, prep).fold(
                                onSuccess = { msg ->
                                    showPosePickerDialog = false
                                    onStatusMessage(msg)
                                },
                                onFailure = { err ->
                                    onStatusMessage("套用姿势模板失败：${err.message ?: "未知错误"}")
                                }
                            )
                        } finally {
                            poseBusy = false
                            onWave8BusyChange(false)
                        }
                    }
                }
            },
            onApplyTemplateWithOptions = wave8Actions.onApplyPoseTemplateWithOptions?.let { applier ->
                { tpl, prep, poseImageOnly ->
                    poseBusy = true
                    onWave8BusyChange(true)
                    scope.launch {
                        try {
                            applier(shot.id, tpl.id, prep, poseImageOnly).fold(
                                onSuccess = { msg ->
                                    showPosePickerDialog = false
                                    onStatusMessage(msg)
                                },
                                onFailure = { err ->
                                    onStatusMessage("套用姿势模板失败：${err.message ?: "未知错误"}")
                                }
                            )
                        } finally {
                            poseBusy = false
                            onWave8BusyChange(false)
                        }
                    }
                }
            },
            onRenameTemplate = wave8Actions.onRenamePoseTemplate?.let { renamer ->
                { tpl, newName, newTag ->
                    scope.launch {
                        renamer(tpl.id, newName, newTag).fold(
                            onSuccess = { updated -> onStatusMessage("已更新姿势模板「${updated.name}」（${updated.categoryTag}）") },
                            onFailure = { err -> onStatusMessage("更新姿势模板失败：${err.message ?: "未知错误"}") }
                        )
                    }
                }
            }
        )
    }
        if (showRepairDialog && wave8Actions.onRepairShotRegion != null) {
        val repairContext = LocalContext.current
        ShotRegionRepairDialog(
            shotId = shot.id,
            shotIndex = shot.shotIndex,
            keyframeLocalPath = shot.keyframeLocalPath,
            busy = repairingRegion,
            onDismiss = { if (!repairingRegion) showRepairDialog = false },
            onConfirm = { instruction, denoise, strokes, rectBoxes, canvasSize, wardrobeEdit ->
                showRepairDialog = false
                repairingRegion = true
                onWave8BusyChange(true)
                scope.launch {
                    try {
                        val maskPath = if ((strokes.isNotEmpty() || rectBoxes.isNotEmpty()) && canvasSize.width > 0 && canvasSize.height > 0) {
                            withContext(Dispatchers.IO) {
                                renderShotRepairMaskPng(
                                    context = repairContext,
                                    shotId = shot.id,
                                    originalImagePath = shot.keyframeLocalPath,
                                    strokes = strokes,
                                    rectBoxes = rectBoxes,
                                    canvasSize = canvasSize
                                )
                            }
                        } else null
                        wave8Actions.onRepairShotRegion.invoke(shot.id, instruction, denoise, maskPath, wardrobeEdit).fold(
                            onSuccess = {
                                val modeNote = when {
                                    rectBoxes.isNotEmpty() -> "（已按语义框选遮罩精修）"
                                    maskPath != null -> "（已按涂抹遮罩局部重绘）"
                                    else -> "（整图定向微调）"
                                }
                                onStatusMessage("镜 #${shot.shotIndex} 局部修图已完成$modeNote")
                            },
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

private data class RepairMaskStroke(
    val points: List<Offset>,
    val strokeWidthPx: Float
)

private fun renderShotRepairMaskPng(
    context: Context,
    shotId: String,
    originalImagePath: String,
    strokes: List<RepairMaskStroke>,
    rectBoxes: List<NormalizedMaskBox> = emptyList(),
    canvasSize: IntSize
): String? {
    if ((strokes.isEmpty() && rectBoxes.isEmpty()) || canvasSize.width <= 0 || canvasSize.height <= 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(originalImagePath, bounds)
    val srcW = bounds.outWidth.takeIf { it > 0 } ?: canvasSize.width
    val srcH = bounds.outHeight.takeIf { it > 0 } ?: canvasSize.height
    val maxSide = 1536f
    val downScale = minOf(1f, maxSide / maxOf(srcW, srcH).toFloat())
    val outW = (srcW * downScale).roundToInt().coerceAtLeast(64)
    val outH = (srcH * downScale).roundToInt().coerceAtLeast(64)
    val scaleX = outW.toFloat() / canvasSize.width.toFloat()
    val scaleY = outH.toFloat() / canvasSize.height.toFloat()
    val strokeScale = (scaleX + scaleY) * 0.5f

    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    val dotPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = AndroidPaint.Style.FILL
    }
    rectBoxes.forEach { box ->
        val px = box.toPixelBounds(outW, outH)
        canvas.drawRect(px[0].toFloat(), px[1].toFloat(), px[2].toFloat(), px[3].toFloat(), dotPaint)
    }
    strokes.forEach { stroke ->
        val pts = stroke.points
        if (pts.isEmpty()) return@forEach
        val w = (stroke.strokeWidthPx * strokeScale).coerceAtLeast(6f)
        if (pts.size == 1) {
            canvas.drawCircle(pts[0].x * scaleX, pts[0].y * scaleY, w * 0.5f, dotPaint)
        } else {
            paint.strokeWidth = w
            val path = AndroidPath().apply {
                moveTo(pts[0].x * scaleX, pts[0].y * scaleY)
                for (i in 1 until pts.size) {
                    lineTo(pts[i].x * scaleX, pts[i].y * scaleY)
                }
            }
            canvas.drawPath(path, paint)
        }
    }
    val outFile = File(context.cacheDir, "shot_mask_${shotId}_${System.currentTimeMillis()}.png")
    FileOutputStream(outFile).use { fos ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
    }
    bitmap.recycle()
    return outFile.takeIf { it.isFile && it.length() > 0L }?.absolutePath
}

@Composable
private fun ShotRegionRepairDialog(
    shotId: String,
    shotIndex: Int,
    keyframeLocalPath: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (instruction: String, denoise: Float, strokes: List<RepairMaskStroke>, rectBoxes: List<NormalizedMaskBox>, canvasSize: IntSize, wardrobeEdit: WardrobeDishevelment?) -> Unit
) {
    var selectedPreset by remember(shotId) { mutableStateOf<WebtoonRepairSemanticPreset?>(WebtoonRepairSemanticPreset.HANDS) }
    var instruction by remember(shotId) { mutableStateOf(WebtoonRepairSemanticPreset.HANDS.instruction) }
    var denoise by remember(shotId) { mutableStateOf(WebtoonRepairSemanticPreset.HANDS.recommendedDenoise) }
    var repairWardrobe by remember(shotId) { mutableStateOf<WardrobeDishevelment?>(null) }
    var brushSizePx by remember(shotId) { mutableStateOf(38f) }
    var strokes by remember(shotId) { mutableStateOf<List<RepairMaskStroke>>(emptyList()) }
    var rectBoxes by remember(shotId) { mutableStateOf<List<NormalizedMaskBox>>(emptyList()) }
    var activePoints by remember(shotId) { mutableStateOf<List<Offset>>(emptyList()) }
    LaunchedEffect(busy) {
        if (busy) activePoints = emptyList()
    }
    var canvasSize by remember(shotId) { mutableStateOf(IntSize.Zero) }
    var detectedFaceBox by remember(shotId, keyframeLocalPath) { mutableStateOf<NormalizedMaskBox?>(null) }
    var aspect by remember(shotId, keyframeLocalPath) { mutableStateOf(0.72f) }
    androidx.compose.runtime.LaunchedEffect(shotId, keyframeLocalPath) {
        val (faceBox, decodedAspect) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val file = java.io.File(keyframeLocalPath)
            val box = if (file.isFile && file.length() > 0L) {
                com.huangguo.drama.data.detectSemanticRepairFaceBox(file.absolutePath)
            } else null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(keyframeLocalPath, opts)
            val ratio = if (opts.outWidth > 0 && opts.outHeight > 0) {
                (opts.outWidth.toFloat() / opts.outHeight.toFloat()).coerceIn(0.45f, 1.8f)
            } else 0.72f
            box to ratio
        }
        detectedFaceBox = faceBox
        aspect = decodedAspect
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.imePadding().padding(12.dp).widthIn(max = 560.dp).fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = HuangguoColors.SurfaceCard
        ) {
            Column(
                modifier = Modifier
                    .padding(16.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("镜 #$shotIndex · 局部重绘 / 画笔遮罩修图", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = HuangguoColors.TextPrimary)
                Text(
                    text = when {
                        strokes.isEmpty() && rectBoxes.isEmpty() -> "点选下方语义模板自动框选区域，或直接用手指涂抹遮罩（全留空则整图低重绘微调）。"
                        rectBoxes.isNotEmpty() -> "已启用 ${rectBoxes.size} 个语义框选区 + ${strokes.size} 笔涂抹遮罩：仅重绘标红区域。"
                        else -> "已涂抹 ${strokes.size} 笔遮罩：仅重绘标红区域，选区外保持原图一致。"
                    },
                    fontSize = 11.5.sp,
                    color = if (strokes.isEmpty() && rectBoxes.isEmpty()) HuangguoColors.TextSecondary else HuangguoColors.FlameOrange
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 280.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .aspectRatio(aspect)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(brushSizePx, busy) {
                                if (busy) return@pointerInput
                                detectTapGestures { pos ->
                                    strokes = strokes + RepairMaskStroke(listOf(pos), brushSizePx)
                                }
                            }
                            .pointerInput(brushSizePx, busy) {
                                if (busy) return@pointerInput
                                detectDragGestures(
                                    onDragStart = { start -> activePoints = listOf(start) },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        activePoints = activePoints + change.position
                                    },
                                    onDragEnd = {
                                        if (activePoints.isNotEmpty()) {
                                            strokes = strokes + RepairMaskStroke(activePoints, brushSizePx)
                                        }
                                        activePoints = emptyList()
                                    },
                                    onDragCancel = { activePoints = emptyList() }
                                )
                            }
                    ) {
                        AsyncImage(
                            model = File(keyframeLocalPath),
                            contentDescription = "待修图分镜 #$shotIndex",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val boxFill = Color(0x55FF6B2B)
                            val boxBorder = Color(0xCCFFD166)
                            rectBoxes.forEach { box ->
                                val l = box.left.coerceIn(0f, 1f) * size.width
                                val t = box.top.coerceIn(0f, 1f) * size.height
                                val r = box.right.coerceIn(0f, 1f) * size.width
                                val b = box.bottom.coerceIn(0f, 1f) * size.height
                                drawRect(color = boxFill, topLeft = Offset(l, t), size = Size((r - l).coerceAtLeast(1f), (b - t).coerceAtLeast(1f)))
                                drawRect(color = boxBorder, topLeft = Offset(l, t), size = Size((r - l).coerceAtLeast(1f), (b - t).coerceAtLeast(1f)), style = Stroke(width = 3f))
                            }
                            val maskColor = Color(0x99FF2E63)
                            fun drawStroke(pts: List<Offset>, width: Float) {
                                if (pts.isEmpty()) return
                                if (pts.size == 1) {
                                    drawCircle(color = maskColor, radius = width * 0.5f, center = pts[0])
                                } else {
                                    val path = Path().apply {
                                        moveTo(pts[0].x, pts[0].y)
                                        for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                                    }
                                    drawPath(
                                        path = path,
                                        color = maskColor,
                                        style = Stroke(width = width, cap = StrokeCap.Round, join = StrokeJoin.Round)
                                    )
                                }
                            }
                            strokes.forEach { drawStroke(it.points, it.strokeWidthPx) }
                            drawStroke(activePoints, brushSizePx)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("画笔", fontSize = 11.sp, color = HuangguoColors.TextMuted)
                    listOf("细" to 22f, "中" to 38f, "粗" to 58f).forEach { (label, px) ->
                        ChipButton(label, kotlin.math.abs(brushSizePx - px) < 1f, !busy) { brushSizePx = px }
                    }
                    ChipButton("撤销", false, !busy && (strokes.isNotEmpty() || rectBoxes.isNotEmpty())) {
                        if (strokes.isNotEmpty()) strokes = strokes.dropLast(1)
                        else rectBoxes = rectBoxes.dropLast(1)
                    }
                    ChipButton("清空遮罩", false, !busy && (strokes.isNotEmpty() || rectBoxes.isNotEmpty())) {
                        strokes = emptyList()
                        rectBoxes = emptyList()
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    WebtoonRepairSemanticPreset.entries.forEach { preset ->
                        ChipButton(preset.label, selectedPreset == preset, !busy) {
                            selectedPreset = preset
                            repairWardrobe = null
                            instruction = preset.instruction
                            denoise = preset.recommendedDenoise
                            rectBoxes = listOf(preset.resolveBoxAroundFace(detectedFaceBox))
                        }
                    }
                }
                Text(
                    text = if (detectedFaceBox != null) "已基于画面人脸/肤色簇动态定位修复框（可继续拖动涂抹微调）" else "未检出明显人脸区域，当前使用默认构图框（建议手动微调）",
                    fontSize = 10.5.sp,
                    color = if (detectedFaceBox != null) HuangguoColors.MangoGold else HuangguoColors.TextMuted
                )
                ShotRepairWardrobePicker(
                    selected = repairWardrobe,
                    busy = busy,
                    denoise = denoise,
                    onSelect = { state ->
                        val previousAuto = repairWardrobe?.let { wardrobeRepairDefaultInstruction(it) }
                        val legacyAuto = repairWardrobe?.let { legacyWardrobeRepairInstruction(it) }
                        val wasAuto = instruction.isBlank() || instruction == previousAuto || instruction == legacyAuto
                        val isPresetText = WebtoonRepairSemanticPreset.entries.any { it.instruction == instruction }
                        repairWardrobe = state
                        if (state == null) {
                            if (instruction == previousAuto) instruction = WebtoonRepairSemanticPreset.HANDS.instruction
                        } else {
                            selectedPreset = null
                            if (state != WardrobeDishevelment.NEAT && (wasAuto || isPresetText)) {
                                instruction = wardrobeRepairDefaultInstruction(state)
                                if (denoise < 0.68f) denoise = 0.68f
                            } else if (state.promptDirective.isNotBlank() && denoise < 0.6f) {
                                denoise = 0.68f
                            }
                            if (strokes.isEmpty()) {
                                rectBoxes = if (state == WardrobeDishevelment.NEAT) {
                                    emptyList()
                                } else {
                                    listOf(NormalizedMaskBox(0.14f, 0.24f, 0.86f, 0.92f))
                                }
                            }
                        }
                    }
                )
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    label = { Text("局部修图指令") },
                    minLines = 2,
                    maxLines = 4,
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                ) {
                    ChipButton("取消", false, !busy, onDismiss)
                    ChipButton(
                        label = if (strokes.isEmpty() && rectBoxes.isEmpty()) "开始定向修图" else "按遮罩局部重绘",
                        selected = true,
                        enabled = !busy && instruction.isNotBlank()
                    ) {
                        onConfirm(instruction.trim(), denoise, strokes, rectBoxes, canvasSize, repairWardrobe)
                    }
                }
            }
        }
    }
}

private fun legacyWardrobeRepairInstruction(state: WardrobeDishevelment): String? =
    if (state == WardrobeDishevelment.FULLY_UNDRESSED) {
        "将蒙版区域内人物的衣物完全褪去并移除全部布料遮挡，重绘为自然全裸的身体，胸部乳头乳晕与下身私密部位按角色自身生理性别清晰自然呈现、结构完整不光滑留白，保持原有人物五官、发型、姿势与蒙版外区域不变"
    } else {
        null
    }

private fun wardrobeRepairDefaultInstruction(state: WardrobeDishevelment): String = when (state) {
    WardrobeDishevelment.FULLY_UNDRESSED ->
        "将蒙版区域内人物的衣物完全褪去并移除全部布料遮挡，重绘为自然全裸的身体；女性角色胸部乳头乳晕与下身生理结构清晰自然呈现、不光滑留白，男性角色下身以柔和白色圣光自然遮挡覆盖；保持原有人物五官、发型、姿势与蒙版外区域不变"
    WardrobeDishevelment.FULLY_UNDRESSED_DRAPED ->
        "将蒙版区域内人物的衣物褪去并改为以柔软被褥自然遮挡身体关键部位，肩颈与锁骨裸露，保持原有人物五官、发型、姿势与蒙版外区域不变"
    else ->
        "将蒙版区域内人物的服装调整为${state.label}状态，按该着装状态重绘衣物与皮肤过渡，保持原有人物五官、发型、姿势与蒙版外区域不变"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShotRepairWardrobePicker(
    selected: WardrobeDishevelment?,
    busy: Boolean,
    denoise: Float,
    onSelect: (WardrobeDishevelment?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val label = when (selected) {
        null -> "保持原服装"
        else -> selected.label
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("服装 / 褪衣选项", fontSize = 12.sp, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.Medium)
                Text("当前：$label", fontSize = 11.sp, color = HuangguoColors.TextMuted)
            }
            androidx.compose.material3.TextButton(onClick = { expanded = !expanded }, enabled = !busy) {
                Text(if (expanded) "收起" else "选择", fontSize = 12.sp)
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
            }
        }
        if (expanded || selected != null) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton("保持原服装", selected == null, !busy) {
                    expanded = false
                    onSelect(null)
                }
                WardrobeDishevelment.entries.forEach { st ->
                    ChipButton(st.label, selected == st, !busy) {
                        expanded = false
                        onSelect(st)
                    }
                }
            }
        }
        if (selected != null && selected.promptDirective.isNotBlank()) {
            Text(
                text = "将叠加：${selected.promptDirective}",
                fontSize = 11.sp,
                color = HuangguoColors.MangoGold
            )
            if (denoise < 0.65f) {
                Text("提示：当前重绘幅度 ${String.format(Locale.US, "%.2f", denoise)} 偏低，衣服可能改不动，建议调到 0.65~0.78。", fontSize = 10.5.sp, color = HuangguoColors.WarningInk)
            } else if (selected.suppressesBaseWardrobe) {
                Text("已启用防穿回负向约束，涂抹/框选对应身体区域后重绘效果更准。", fontSize = 10.5.sp, color = HuangguoColors.TextMuted)
            }
        }
    }
}
