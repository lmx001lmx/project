package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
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
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class ShotMediaExistenceSnapshot(
    val hasKeyframe: Boolean = false,
    val hasAudio: Boolean = false,
    val hasVideo: Boolean = false
)

fun computeShotMediaExistence(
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
