package com.huangguo.drama.ui.workbench

import com.huangguo.drama.runCatchingCancellable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.hasPendingRemoteTask
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.SfxCueType
import com.huangguo.drama.media.ShotTransitionType
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val SFX_CUE_CYCLE = listOf(
    "", "slap", "boom", "heartbeat", "shatter", "whoosh",
    "rain", "thunder", "sword", "footsteps", "door", "wind", "none"
)

private val TRANSITION_TYPE_CYCLE = listOf("cut", "flash_white", "fade_black")

internal data class ShotMediaExistenceSnapshot(
    val hasKeyframe: Boolean = false,
    val hasAudio: Boolean = false,
    val hasVideo: Boolean = false
)

internal fun computeShotMediaExistence(
    keyframeLocalPath: String,
    localAudioPath: String,
    localVideoPath: String,
    fileExists: (String) -> Boolean = { path -> File(path).exists() }
): ShotMediaExistenceSnapshot = ShotMediaExistenceSnapshot(
    hasKeyframe = keyframeLocalPath.isNotBlank() && fileExists(keyframeLocalPath),
    hasAudio = localAudioPath.isNotBlank() && fileExists(localAudioPath),
    hasVideo = localVideoPath.isNotBlank() && fileExists(localVideoPath)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryboardShotCard(
    shot: StoryboardShot,
    shots: List<StoryboardShot>,
    fullIndex: Int,
    selectedEpisodeId: String,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    videoConfigs: List<VideoModelConfig>,
    takes: List<ShotTake>,
    busyShotActions: Set<String>,
    lockedShotIds: Set<String>,
    episodeReviewNotes: List<ShotReviewNote>,
    compiledPromptsByShot: Map<String, CompiledPromptPreview>,
    isHighlighted: Boolean,
    isReorderingShots: Boolean,
    editingLastFrameShotId: String?,
    lastFrameUrlDraft: String,
    onEditingLastFrameShotIdChange: (String?) -> Unit,
    onLastFrameUrlDraftChange: (String) -> Unit,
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
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShot: (String) -> Unit,
    onEditShot: (StoryboardShot) -> Unit,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit,
    onToggleShotLocked: (shotId: String) -> Unit,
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
    onSpeakDialogue: (String) -> Unit,
    onCopyCompiledPrompt: (AnnotatedString, String) -> Unit,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope,
    projectVideoOverride: String = "",
    projectModelOverride: String = ""
) {
    val resume = shot.hasPendingRemoteTask()
    val requestedProvider = if (resume) shot.providerId else projectVideoOverride.ifBlank { shot.providerId }.trim()
    val config = videoConfigs.firstOrNull { it.providerType.id == requestedProvider }
        ?: if (resume) null else videoConfigs.firstOrNull { it.providerType == VideoProviderType.LOCAL_DEMO }
    val providerId = config?.providerType?.id ?: requestedProvider
    val provider = VideoProviderType.entries.firstOrNull { it.id == providerId }
    val providerBadge = provider?.shortBadge ?: providerId
    val model = (if (resume) shot.modelName else projectModelOverride).ifBlank {
        config?.modelName ?: provider?.defaultModel.orEmpty()
    }
    val isBusy = shot.status == ShotStatus.SUBMITTING || "video:${shot.id}" in busyShotActions
    val canMoveUp = fullIndex > 0
    val canMoveDown = fullIndex in 0 until shots.lastIndex
    val isShotLocked = shot.id in lockedShotIds
    val isLockBusy = "lock:${shot.id}" in busyShotActions
    val shotReviewNotes = episodeReviewNotes.filter { it.shotId == shot.id }
    val shotHasBusyAction = busyShotActions.any { it.endsWith(":${shot.id}") }
    var mediaExistence by remember(shot.id) { mutableStateOf(ShotMediaExistenceSnapshot()) }
    LaunchedEffect(
        shot.id,
        shot.keyframeLocalPath,
        shot.localAudioPath,
        shot.localVideoPath,
        shot.status,
        shotHasBusyAction
    ) {
        mediaExistence = withContext(Dispatchers.IO) {
            computeShotMediaExistence(
                keyframeLocalPath = shot.keyframeLocalPath,
                localAudioPath = shot.localAudioPath,
                localVideoPath = shot.localVideoPath
            )
        }
    }
    val unresolvedShotNotes = shotReviewNotes.filter { !it.resolved }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(
                width = if (isHighlighted) 2.dp else 1.dp,
                color = if (isHighlighted) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Shot Header: Index, Scale/Camera/Duration, Reorder, Status Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "镜 #${shot.shotIndex}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "${shot.scale.label} · ${shot.cameraMovement.label} · ${shot.durationSeconds}s",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                modifier = Modifier.testTag("shot_order_${shot.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ChipButton(
                    label = "上移",
                    selected = false,
                    enabled = canMoveUp && !isReorderingShots
                ) {
                    onReorderShot(selectedEpisodeId, shot.id, true)
                }
                ChipButton(
                    label = "下移",
                    selected = false,
                    enabled = canMoveDown && !isReorderingShots
                ) {
                    onReorderShot(selectedEpisodeId, shot.id, false)
                }
                ShotStatusBadge(status = shot.status, progressPercent = shot.progressPercent)
            }
        }

        // Lock Toggle Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ChipButton(
                label = if (isShotLocked) "已定稿锁定" else "锁定定稿",
                selected = isShotLocked,
                enabled = !isLockBusy
            ) {
                onToggleShotLocked(shot.id)
            }
            if (isShotLocked) {
                Text(
                    text = "已保护，批量重生成时跳过",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.sp
                )
            }
        }

        // Unresolved Review Banner
        if (unresolvedShotNotes.isNotEmpty()) {
            val primaryNote = unresolvedShotNotes.first()
            val countSuffix = if (unresolvedShotNotes.size > 1) " 等${unresolvedShotNotes.size}条" else ""
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.ErrorSoftBg)
                    .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.28f), RoundedCornerShape(8.dp))
                    .clickable { onToggleExpandedReview(shot.id) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "待返修 · ${primaryNote.tag.label}$countSuffix：${primaryNote.comment}",
                    color = HuangguoColors.ErrorInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (isBusy || resume) {
            LinearProgressIndicator(
                progress = { (shot.progressPercent / 100f).coerceIn(0.05f, 1f) },
                color = HuangguoColors.MangoGold,
                trackColor = HuangguoColors.SurfaceElevated,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
            )
        }

        // Keyframe Thumbnail + Visual Prompt
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            val kfExists = mediaExistence.hasKeyframe
            if (kfExists) {
                AsyncImage(
                    model = File(shot.keyframeLocalPath),
                    contentDescription = "首帧图预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(56.dp)
                        .height(96.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                )
            }
            Text(
                text = shot.visualPrompt,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f)
            )
        }

        // Narration & Dialogue
        if (shot.narration.isNotBlank()) {
            ShotSpeechStrip(
                badge = "旁白",
                badgeColor = HuangguoColors.SkyProcessing,
                badgeBg = HuangguoColors.InfoSoftBg,
                containerBg = HuangguoColors.InsetSurface,
                text = shot.narration,
                textColor = HuangguoColors.TextSecondary,
                contentDescription = "试听旁白",
                iconTint = HuangguoColors.SkyProcessing,
                onSpeak = { onSpeakDialogue(shot.narration) }
            )
        }
        if (shot.dialogue.isNotBlank()) {
            ShotSpeechStrip(
                badge = "台词",
                badgeColor = HuangguoColors.WarningInk,
                badgeBg = HuangguoColors.WarningSoftBg,
                containerBg = HuangguoColors.SurfaceDark,
                text = shot.dialogue,
                textColor = HuangguoColors.WarningInk,
                contentDescription = "试听台词",
                iconTint = HuangguoColors.MangoGold,
                onSpeak = { onSpeakDialogue(shot.dialogue) }
            )
        }

        val routeLabel = when {
            resume -> "续接原任务"
            projectVideoOverride.isNotBlank() -> "项目指定供应商"
            projectModelOverride.isNotBlank() -> "项目指定模型"
            else -> "新任务首选"
        }
        Text("$routeLabel · $providerBadge · $model", color = HuangguoColors.TextSecondary, fontSize = 11.sp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(VideoProviderType.entries, key = { it.id }) { p ->
                val active = providerId == p.id
                val cfg = videoConfigs.firstOrNull { it.providerType == p }
                val ready = p == VideoProviderType.LOCAL_DEMO || cfg?.isReadyForRemote() == true
                Text(
                    text = if (ready) p.shortBadge else "${p.shortBadge}(未配Key)",
                    color = when {
                        active -> Color.White
                        ready -> HuangguoColors.TextSecondary
                        else -> HuangguoColors.TextMuted
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                        .clickable(enabled = !isBusy && !resume && !isShotLocked && !active && projectVideoOverride.isBlank()) {
                            onSaveShot(shot.copy(providerId = p.id))
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        if (shot.errorMessage.isNotBlank()) {
            Text(
                text = "提示：${shot.errorMessage}",
                color = HuangguoColors.ErrorInk,
                fontSize = 11.sp
            )
        }

        // Audio / Keyframe / Timeline / SFX / Transition / Asset Binding section
        ShotPipelineAndTimelineSection(
            shot = shot,
            characters = characters,
            scenes = scenes,
            busyShotActions = busyShotActions,
            hasKeyframe = mediaExistence.hasKeyframe,
            hasAudio = mediaExistence.hasAudio,
            editingLastFrameShotId = editingLastFrameShotId,
            lastFrameUrlDraft = lastFrameUrlDraft,
            onEditingLastFrameShotIdChange = onEditingLastFrameShotIdChange,
            onLastFrameUrlDraftChange = onLastFrameUrlDraftChange,
            onGenerateKeyframe = onGenerateKeyframe,
            onExtractPrevTailFrame = onExtractPrevTailFrame,
            onGenerateShotAudio = onGenerateShotAudio,
            onApplyLipSync = onApplyLipSync,
            onUpdateShotLastFrame = onUpdateShotLastFrame,
            onUpdateShotSfxTransition = onUpdateShotSfxTransition,
            onUpdateShotTimeline = onUpdateShotTimeline,
            onUpdateShotAssetBindings = onUpdateShotAssetBindings
        )

        // Advanced Actions + Inline Drawers + Takes + Primary Action Row
        ShotAdvancedActionsAndDrawersSection(
            shot = shot,
            shots = shots,
            fullIndex = fullIndex,
            selectedEpisodeId = selectedEpisodeId,
            takes = takes,
            busyShotActions = busyShotActions,
            lockedShotIds = lockedShotIds,
            shotReviewNotes = shotReviewNotes,
            unresolvedShotNotes = unresolvedShotNotes,
            compiledPromptsByShot = compiledPromptsByShot,
            providerBadge = providerBadge,
            isBusy = isBusy,
            hasVideo = mediaExistence.hasVideo,
            canMoveUp = canMoveUp,
            canMoveDown = canMoveDown,
            playingAudioShotId = playingAudioShotId,
            onTogglePlayShotAudio = onTogglePlayShotAudio,
            wave8MultiSelectMode = wave8MultiSelectMode,
            wave8Selection = wave8Selection,
            onToggleWave8SelectShot = onToggleWave8SelectShot,
            wave8Busy = wave8Busy,
            onWave8BusyChange = onWave8BusyChange,
            wave8Actions = wave8Actions,
            isCopyingShotVideo = isCopyingShotVideo,
            isLoadingAbTakes = isLoadingAbTakes,
            abCompareShotId = abCompareShotId,
            onRequestAbCompare = onRequestAbCompare,
            onRequestImportCustomAudio = onRequestImportCustomAudio,
            onRequestImportLocalVideo = onRequestImportLocalVideo,
            expandedTakesShotId = expandedTakesShotId,
            onToggleExpandedTakes = onToggleExpandedTakes,
            expandedPromptShotId = expandedPromptShotId,
            onToggleExpandedPrompt = onToggleExpandedPrompt,
            expandedReviewShotId = expandedReviewShotId,
            onToggleExpandedReview = onToggleExpandedReview,
            reviewNoteTagDraft = reviewNoteTagDraft,
            onReviewNoteTagDraftChange = onReviewNoteTagDraftChange,
            reviewNoteCommentDraft = reviewNoteCommentDraft,
            onReviewNoteCommentDraftChange = onReviewNoteCommentDraftChange,
            expandedExtractFrameShotId = expandedExtractFrameShotId,
            onToggleExpandedExtractFrame = onToggleExpandedExtractFrame,
            extractFrameMsDraft = extractFrameMsDraft,
            onExtractFrameMsDraftChange = onExtractFrameMsDraftChange,
            onDuplicateShot = onDuplicateShot,
            onApplyPrevShotLastFrame = onApplyPrevShotLastFrame,
            onListShotTakes = onListShotTakes,
            onRestoreShotTake = onRestoreShotTake,
            onAddReviewNote = onAddReviewNote,
            onToggleReviewNoteResolved = onToggleReviewNoteResolved,
            onDeleteReviewNote = onDeleteReviewNote,
            onExtractShotFrameAtMs = onExtractShotFrameAtMs,
            onSelectTake = onSelectTake,
            onPreviewShot = onPreviewShot,
            onGenerateShot = onGenerateShot,
            onEditShot = onEditShot,
            onDeleteShot = onDeleteShot,
            onCopyCompiledPrompt = onCopyCompiledPrompt,
            onStatusMessage = onStatusMessage,
            scope = scope
        )
    }
}

@Composable
private fun ShotSpeechStrip(
    badge: String,
    badgeColor: Color,
    badgeBg: Color,
    containerBg: Color,
    text: String,
    textColor: Color,
    contentDescription: String,
    iconTint: Color,
    onSpeak: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(containerBg)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = badge,
            color = badgeColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(5.dp))
                .background(badgeBg)
                .padding(horizontal = 5.dp, vertical = 2.dp)
        )
        Text(
            text = text,
            color = textColor,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f)
        )
        IconButton(onClick = onSpeak) {
            Icon(
                imageVector = HuangguoIcons.RecordVoiceOver,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ShotPipelineAndTimelineSection(
    shot: StoryboardShot,
    characters: List<CharacterAsset>,
    scenes: List<SceneAsset>,
    busyShotActions: Set<String>,
    hasKeyframe: Boolean = false,
    hasAudio: Boolean = false,
    editingLastFrameShotId: String?,
    lastFrameUrlDraft: String,
    onEditingLastFrameShotIdChange: (String?) -> Unit,
    onLastFrameUrlDraftChange: (String) -> Unit,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit,
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit,
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit
) {
    val kfBusy = "keyframe:${shot.id}" in busyShotActions
    val tailBusy = "tail:${shot.id}" in busyShotActions
    val audioBusy = "audio:${shot.id}" in busyShotActions
    val lipBusy = "lipsync:${shot.id}" in busyShotActions

    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "keyframe_${shot.id}") {
            ChipButton(
                label = when {
                    kfBusy -> "生图中..."
                    hasKeyframe -> "首帧图✓(重绘)"
                    else -> "1.出首帧图"
                },
                selected = hasKeyframe,
                enabled = !kfBusy
            ) { onGenerateKeyframe(shot.id) }
        }
        if (shot.shotIndex > 1) {
            item(key = "prev_tail_${shot.id}") {
                ChipButton(
                    label = if (tailBusy) "提取中..." else "衔接上一镜尾帧",
                    selected = false,
                    enabled = !tailBusy
                ) {
                    onExtractPrevTailFrame(shot.id)
                }
            }
        }
        item(key = "last_frame_${shot.id}") {
            val lastFrameLocked = shot.lastFrameUrl.isNotBlank()
            val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
            ChipButton(
                label = when {
                    lastFrameBusy -> "保存尾帧中..."
                    lastFrameLocked -> "已锁尾帧"
                    else -> "锁定尾帧"
                },
                selected = lastFrameLocked || editingLastFrameShotId == shot.id,
                enabled = !lastFrameBusy
            ) {
                if (editingLastFrameShotId == shot.id) {
                    onEditingLastFrameShotIdChange(null)
                } else {
                    onEditingLastFrameShotIdChange(shot.id)
                    onLastFrameUrlDraftChange(shot.lastFrameUrl)
                }
            }
        }
        if (shot.dialogue.isNotBlank() || shot.narration.isNotBlank()) {
            item(key = "audio_${shot.id}") {
                ChipButton(
                    label = when {
                        audioBusy -> "配音中..."
                        hasAudio -> "配音✓(${shot.audioDurationMs / 1000}s)"
                        else -> "2.生成配音"
                    },
                    selected = hasAudio,
                    enabled = !audioBusy
                ) { onGenerateShotAudio(shot.id) }
            }
        }
        if (hasAudio && shot.remoteVideoUrl.isNotBlank()) {
            item(key = "lipsync_${shot.id}") {
                ChipButton(
                    label = when {
                        lipBusy -> "对口型中..."
                        shot.lipSyncedVideoPath.isNotBlank() -> "口型✓"
                        else -> "3.对口型"
                    },
                    selected = shot.lipSyncedVideoPath.isNotBlank(),
                    enabled = !lipBusy
                ) { onApplyLipSync(shot.id) }
            }
        }
    }

    if (editingLastFrameShotId == shot.id) {
        val lastFrameBusy = "lastframe:${shot.id}" in busyShotActions
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceDark)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = lastFrameUrlDraft,
                onValueChange = onLastFrameUrlDraftChange,
                label = { Text("尾帧参考图 URL") },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = { onEditingLastFrameShotIdChange(null) }) {
                    Text("取消", color = HuangguoColors.TextSecondary, fontSize = 12.sp)
                }
                TextButton(
                    enabled = !lastFrameBusy,
                    onClick = {
                        val url = lastFrameUrlDraft.trim()
                        onEditingLastFrameShotIdChange(null)
                        onUpdateShotLastFrame(shot.id, url)
                    }
                ) {
                    Text("保存尾帧", color = HuangguoColors.MangoGold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    // SFX, Transition, Trim Start & Audio Offset quick toggle row
    val currentSfxLabel = if (shot.sfxCue.isBlank()) "自动" else SfxCueType.fromId(shot.sfxCue).label
    val currentTransitionLabel = ShotTransitionType.fromId(shot.transitionType).label
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChipButton(
            label = "音效：$currentSfxLabel",
            selected = shot.sfxCue.isNotBlank() && shot.sfxCue != "none"
        ) {
            val curIdx = SFX_CUE_CYCLE.indexOf(shot.sfxCue.lowercase(Locale.US))
            val nextSfx = SFX_CUE_CYCLE[(curIdx + 1) % SFX_CUE_CYCLE.size]
            onUpdateShotSfxTransition(shot.id, nextSfx, shot.transitionType)
        }
        ChipButton(
            label = "转场：$currentTransitionLabel",
            selected = shot.transitionType.lowercase(Locale.US) != "cut"
        ) {
            val curIdx = TRANSITION_TYPE_CYCLE.indexOf(shot.transitionType.lowercase(Locale.US))
            val nextTrans = TRANSITION_TYPE_CYCLE[(curIdx + 1) % TRANSITION_TYPE_CYCLE.size]
            onUpdateShotSfxTransition(shot.id, shot.sfxCue, nextTrans)
        }
        val trimLabel = if (shot.trimStartMs > 0L) "入点：+${shot.trimStartMs}ms" else "入点：0ms"
        ChipButton(
            label = trimLabel,
            selected = shot.trimStartMs > 0L
        ) {
            val trimCycle = listOf(0L, 300L, 600L, 1000L)
            val idx = trimCycle.indexOf(shot.trimStartMs)
            val nextTrim = trimCycle[(idx + 1) % trimCycle.size]
            onUpdateShotTimeline(shot.id, nextTrim, shot.trimEndMs, shot.audioOffsetMs)
        }
        val offsetLabel = when {
            shot.audioOffsetMs > 0L -> "口型：+${shot.audioOffsetMs}ms"
            shot.audioOffsetMs < 0L -> "口型：${shot.audioOffsetMs}ms"
            else -> "口型：0ms"
        }
        ChipButton(
            label = offsetLabel,
            selected = shot.audioOffsetMs != 0L
        ) {
            val offsetCycle = listOf(0L, 150L, 300L, -150L, -300L)
            val idx = offsetCycle.indexOf(shot.audioOffsetMs)
            val nextOffset = offsetCycle[(idx + 1) % offsetCycle.size]
            onUpdateShotTimeline(shot.id, shot.trimStartMs, shot.trimEndMs, nextOffset)
        }
        if (shot.characterIds.size >= 2) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.MangoGold.copy(alpha = 0.16f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "多角色锁定(${shot.characterIds.size}人)",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }

    if (characters.isNotEmpty() || scenes.isNotEmpty()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "资产绑定",
                color = HuangguoColors.TextMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
            characters.forEach { ch ->
                val isBound = ch.id in shot.characterIds
                ChipButton(
                    label = if (isBound) "✓ ${ch.name}" else ch.name,
                    selected = isBound
                ) {
                    val nextCharIds = if (isBound) {
                        shot.characterIds.filterNot { it == ch.id }
                    } else {
                        shot.characterIds + ch.id
                    }
                    onUpdateShotAssetBindings(shot.id, nextCharIds, shot.sceneId)
                }
            }
            if (scenes.isNotEmpty()) {
                val boundScene = scenes.firstOrNull { it.id == shot.sceneId }
                ChipButton(
                    label = if (boundScene != null) "场景：${boundScene.name}" else "场景：未绑定",
                    selected = boundScene != null
                ) {
                    val sceneCycle = listOf("") + scenes.map { it.id }
                    val curIdx = sceneCycle.indexOf(shot.sceneId)
                    val nextSceneId = sceneCycle[(curIdx + 1) % sceneCycle.size]
                    onUpdateShotAssetBindings(shot.id, shot.characterIds, nextSceneId)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShotAdvancedActionsAndDrawersSection(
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
