package com.huangguo.drama.ui.workbench

import com.huangguo.drama.runCatchingCancellable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal val SFX_CUE_CYCLE = listOf(
    "", "slap", "boom", "heartbeat", "shatter", "whoosh",
    "rain", "thunder", "sword", "footsteps", "door", "wind", "none"
)

internal val TRANSITION_TYPE_CYCLE = listOf("cut", "flash_white", "fade_black")


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShotAdvancedActionsAndDrawersSection(
    shot: StoryboardShot,
    shots: List<StoryboardShot>,
    fullIndex: Int,
    selectedEpisodeId: String,
    takes: List<ShotTake>,
    busyShotActions: Set<String>,
    lockedShotIds: Set<String>,
    shotReviewNotes: List<ShotReviewNote>,
    unresolvedShotNotes: List<ShotReviewNote>,
    compiledPromptsByShot: Map<String, CompiledPromptPreview>,
    providerBadge: String,
    isBusy: Boolean,
    hasVideo: Boolean = false,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    playingAudioShotId: String?,
    onTogglePlayShotAudio: (StoryboardShot) -> Unit,
    wave8MultiSelectMode: Boolean,
    wave8Selection: Wave8StoryboardSelectionState,
    onToggleWave8SelectShot: (String) -> Unit,
    wave8Busy: Boolean,
    onWave8BusyChange: (Boolean) -> Unit,
    wave8Actions: StudioWave8Actions,
    isCopyingShotVideo: Boolean,
    isLoadingAbTakes: Boolean,
    abCompareShotId: String?,
    onRequestAbCompare: (StoryboardShot) -> Unit,
    onRequestImportCustomAudio: (String) -> Unit,
    onRequestImportLocalVideo: (String) -> Unit,
    expandedTakesShotId: String?,
    onToggleExpandedTakes: (String) -> Unit,
    expandedPromptShotId: String?,
    onToggleExpandedPrompt: (String) -> Unit,
    expandedReviewShotId: String?,
    onToggleExpandedReview: (String) -> Unit,
    reviewNoteTagDraft: ReviewIssueTag,
    onReviewNoteTagDraftChange: (ReviewIssueTag) -> Unit,
    reviewNoteCommentDraft: String,
    onReviewNoteCommentDraftChange: (String) -> Unit,
    expandedExtractFrameShotId: String?,
    onToggleExpandedExtractFrame: (String) -> Unit,
    extractFrameMsDraft: String,
    onExtractFrameMsDraftChange: (String) -> Unit,
    onDuplicateShot: (shotId: String) -> Unit,
    onApplyPrevShotLastFrame: (shotId: String) -> Unit,
    onListShotTakes: (shotId: String) -> List<ShotTakeRecord>,
    onRestoreShotTake: (shotId: String, takePath: String) -> Unit,
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit,
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit,
    onDeleteReviewNote: (noteId: String) -> Unit,
    onExtractShotFrameAtMs: (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Unit,
    onSelectTake: (String, ShotTake) -> Unit,
    onPreviewShot: (shotId: String, shotNumber: Int, videoPath: String) -> Unit,
    onGenerateShot: (String) -> Unit,
    onEditShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onCopyCompiledPrompt: (AnnotatedString, String) -> Unit,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope
) {
    val dupBusy = "dup:${shot.id}" in busyShotActions
    val localVideoBusy = "local_video:${shot.id}" in busyShotActions
    val prevLastFrameBusy = "prev_last_frame:${shot.id}" in busyShotActions
    val promptPreviewBusy = "prompt_preview:${shot.id}" in busyShotActions
    val isPlayingThisShotAudio = playingAudioShotId == shot.id

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (shot.localAudioPath.isNotBlank()) {
            ChipButton(
                label = if (isPlayingThisShotAudio) "停止" else "试听配音",
                selected = isPlayingThisShotAudio
            ) {
                onTogglePlayShotAudio(shot)
            }
        }
        if (wave8MultiSelectMode) {
            ChipButton(
                label = if (wave8Selection.isSelected(shot.id)) "已选中" else "勾选",
                selected = wave8Selection.isSelected(shot.id)
            ) {
                onToggleWave8SelectShot(shot.id)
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
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            hasPreLipSyncBackup = hasPreLipSyncBackupForShot(shot, takes),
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
            onMoveUp = {
                if (canMoveUp) {
                    scope.launch {
                        wave8Actions.onMoveShot(selectedEpisodeId, shot.id, fullIndex - 1)
                            .onFailure { onStatusMessage("上移失败：${it.message ?: "未知错误"}") }
                    }
                }
            },
            onMoveDown = {
                if (canMoveDown) {
                    scope.launch {
                        wave8Actions.onMoveShot(selectedEpisodeId, shot.id, fullIndex + 1)
                            .onFailure { onStatusMessage("下移失败：${it.message ?: "未知错误"}") }
                    }
                }
            },
            onOpenAiRewrite = { id -> wave8Actions.onOpenSingleShotRewrite(id) },
            onImportCustomAudio = onRequestImportCustomAudio,
            onRollbackLipSync = { id ->
                scope.launch {
                    onWave8BusyChange(true)
                    try {
                        wave8Actions.onRollbackLipSync(id)
                            .onSuccess { onStatusMessage("已回滚到口型同步前原片") }
                            .onFailure { onStatusMessage("回滚失败：${it.message ?: "未知错误"}") }
                    } finally {
                        onWave8BusyChange(false)
                    }
                }
            },
            isBusy = wave8Busy
        )
        ChipButton(
            label = if (localVideoBusy || isCopyingShotVideo) "导入中..." else "导入本地视频",
            selected = false,
            enabled = !localVideoBusy && !isCopyingShotVideo
        ) {
            onRequestImportLocalVideo(shot.id)
        }
        if (shot.shotIndex > 1) {
            ChipButton(
                label = if (prevLastFrameBusy) "承接中..." else "承接上镜尾帧",
                selected = false,
                enabled = !prevLastFrameBusy
            ) {
                onApplyPrevShotLastFrame(shot.id)
            }
        }
        ChipButton(
            label = if (expandedTakesShotId == shot.id) "收起历史版本" else "历史版本 (Take)",
            selected = expandedTakesShotId == shot.id
        ) {
            onToggleExpandedTakes(shot.id)
        }
        ChipButton(
            label = if (isLoadingAbTakes && abCompareShotId == shot.id) "加载Take..." else "A/B 对比",
            selected = abCompareShotId == shot.id,
            enabled = !isLoadingAbTakes
        ) {
            onRequestAbCompare(shot)
        }
        ChipButton(
            label = if (promptPreviewBusy) "编译中..." else "查看最终提示词",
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
        val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
        if (shot.localVideoPath.isNotBlank() || shot.status == ShotStatus.COMPLETED) {
            ChipButton(
                label = if (extractFrameBusy) "抽帧中..." else "精准抽帧",
                selected = expandedExtractFrameShotId == shot.id,
                enabled = !extractFrameBusy
            ) {
                onToggleExpandedExtractFrame(shot.id)
            }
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

    if (expandedExtractFrameShotId == shot.id) {
        val extractFrameBusy = "extract_frame:${shot.id}" in busyShotActions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "精准毫秒级抽帧（抽取并承接至下一镜首帧）",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(500L to "0.5s", 1500L to "1.5s", 3000L to "3.0s").forEach { (msVal, lbl) ->
                    ChipButton(
                        label = lbl,
                        selected = extractFrameMsDraft.trim() == msVal.toString()
                    ) {
                        onExtractFrameMsDraftChange(msVal.toString())
                    }
                }
            }
            OutlinedTextField(
                value = extractFrameMsDraft,
                onValueChange = onExtractFrameMsDraftChange,
                label = { Text("抽帧时间戳 (毫秒)") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                ChipButton(
                    label = if (extractFrameBusy) "抽帧中..." else "抽取并设为下镜首帧",
                    selected = true,
                    enabled = !extractFrameBusy
                ) {
                    val parsedMs = extractFrameMsDraft.trim().toLongOrNull()?.coerceAtLeast(0L) ?: 1500L
                    onExtractShotFrameAtMs(shot.id, parsedMs, true)
                    onToggleExpandedExtractFrame(shot.id)
                }
            }
        }
    }

    val isTakesExpanded = expandedTakesShotId == shot.id
    val shotHasBusyAction = busyShotActions.any { it.endsWith(":${shot.id}") }
    var takeRecords by remember(shot.id) { mutableStateOf<List<ShotTakeRecord>>(emptyList()) }
    LaunchedEffect(isTakesExpanded, shot.id, shot.status, shot.localVideoPath, takes, shotHasBusyAction) {
        if (isTakesExpanded) {
            takeRecords = withContext(Dispatchers.IO) {
                runCatchingCancellable { onListShotTakes(shot.id) }.getOrElse { emptyList() }
            }
        }
    }
    if (isTakesExpanded) {
        val restoreBusy = "restore_take:${shot.id}" in busyShotActions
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
                text = "历史版本记录 (${takeRecords.size})",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
            if (takeRecords.isEmpty()) {
                Text(
                    text = "暂无历史版本记录",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            } else {
                takeRecords.forEach { record ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = record.label.ifBlank { File(record.filePath).name },
                                color = HuangguoColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = File(record.filePath).name,
                                color = HuangguoColors.TextMuted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        ChipButton(
                            label = if (restoreBusy) "恢复中..." else "恢复此版",
                            selected = false,
                            enabled = !restoreBusy
                        ) {
                            onRestoreShotTake(shot.id, record.filePath)
                        }
                    }
                }
            }
        }
    }

    if (expandedPromptShotId == shot.id) {
        val compiled = compiledPromptsByShot[shot.id]
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface)
                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (compiled == null) {
                Text(
                    text = "正在编译最终提示词...",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "最终编译提示词 · 约 ${compiled.estimatedTokens} tokens",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    ChipButton(
                        label = "一键复制",
                        selected = true
                    ) {
                        val combined = buildString {
                            append(compiled.positivePrompt)
                            if (compiled.negativePrompt.isNotBlank()) {
                                append("\n\nNegative: ")
                                append(compiled.negativePrompt)
                            }
                        }
                        onCopyCompiledPrompt(
                            AnnotatedString(combined),
                            "已复制镜 #${shot.shotIndex} 最终提示词到剪贴板"
                        )
                    }
                }
                Text(
                    text = "正向：${compiled.positivePrompt}",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp
                )
                if (compiled.negativePrompt.isNotBlank()) {
                    Text(
                        text = "负向：${compiled.negativePrompt}",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
    }

    // Multi-version Gacha Takes Pool
    val shotTakes = takes.filter { it.shotId == shot.id }
    if (shotTakes.size > 1) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(shotTakes.withIndex().toList(), key = { it.value.id }) { (idx, take) ->
                val current = take.isSelected && shot.status == ShotStatus.COMPLETED &&
                    take.localVideoPath.isNotBlank() && take.localVideoPath == shot.localVideoPath
                ChipButton(
                    label = "版本#${shotTakes.size - idx}" + if (current) "✓" else "",
                    selected = current
                ) { onSelectTake(shot.id, take) }
            }
        }
    }

    // Bottom Primary Action Row
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasVideo) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SuccessSoftBg)
                    .clickable { onPreviewShot(shot.id, shot.shotIndex, shot.localVideoPath) }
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
                .clickable(enabled = !isBusy && shot.id !in lockedShotIds) { onGenerateShot(shot.id) }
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
                        shot.hasPendingRemoteTask() -> "续接 $providerBadge 任务"
                        hasVideo -> "用 $providerBadge 重绘"
                        else -> "用 $providerBadge 生成"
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
