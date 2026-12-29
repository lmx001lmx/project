package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotImageSummary
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.PersistenceScope
import com.huangguo.drama.domain.model.ResolvedShotContinuity
import com.huangguo.drama.domain.model.ReviewStatus
import com.huangguo.drama.domain.model.ShotContinuityOverride
import com.huangguo.drama.domain.model.ShotOverrideAction
import com.huangguo.drama.domain.model.ShotPriorityTier
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StateProvenanceKind
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.ShotStatusBadge
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StoryboardShotCard(
    shot: StoryboardShot,
    shots: List<StoryboardShot>,
    fullIndex: Int,
    selectedEpisodeId: String,
    busyShotActions: Set<String>,
    lockedShotIds: Set<String>,
    episodeReviewNotes: List<ShotReviewNote>,
    compiledPromptsByShot: Map<String, CompiledPromptPreview>,
    isHighlighted: Boolean,
    isReorderingShots: Boolean,
    expandedPromptShotId: String?,
    onToggleExpandedPrompt: (String) -> Unit,
    expandedReviewShotId: String?,
    onToggleExpandedReview: (String) -> Unit,
    reviewNoteTagDraft: ReviewIssueTag,
    onReviewNoteTagDraftChange: (ReviewIssueTag) -> Unit,
    reviewNoteCommentDraft: String,
    onReviewNoteCommentDraftChange: (String) -> Unit,
    wave8MultiSelectMode: Boolean,
    wave8Selection: Wave8StoryboardSelectionState,
    onToggleWave8SelectShot: (String) -> Unit,
    wave8Busy: Boolean,
    onWave8BusyChange: (Boolean) -> Unit,
    wave8Actions: StudioWave8Actions,
    onDeleteShot: (String) -> Unit,
    onEditShot: (StoryboardShot) -> Unit,
    onPickLocalImage: ((StoryboardShot) -> Unit)? = null,
    onGenerateKeyframe: (String) -> Unit,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onToggleShotLocked: (shotId: String) -> Unit,
    onDuplicateShot: (shotId: String) -> Unit,
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit,
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit,
    onDeleteReviewNote: (noteId: String) -> Unit,
    onPreviewShot: (shotId: String, shotNumber: Int, imagePath: String) -> Unit,
    onCopyCompiledPrompt: (AnnotatedString, String) -> Unit,
    onStatusMessage: (String) -> Unit,
    scope: CoroutineScope,
    projectImageOverride: String = "",
    projectModelOverride: String = "",
    resolvedContinuity: ResolvedShotContinuity? = null,
    onApplyContinuityOverride: ((ShotContinuityOverride) -> Unit)? = null,
    onRemoveContinuityOverride: ((String) -> Unit)? = null
) {
    val modelActions = wave8Actions.shotModels
    var profileId by remember(shot.id, modelActions?.chapterRevision) { mutableStateOf<String?>(if (modelActions == null) "" else null) }
    var imageSummary by remember(shot.id, modelActions?.chapterRevision) {
        mutableStateOf<ShotImageSummary?>(if (modelActions?.loadSummary == null) ShotImageSummary(ShotImageMode.TEXT_TO_IMAGE, "", 0, false, false) else null)
    }
    var switchingMode by remember(shot.id) { mutableStateOf(false) }
    var switchingDirection by remember(shot.id) { mutableStateOf(false) }
    var modelReadFailed by remember(shot.id, modelActions?.chapterRevision) { mutableStateOf(false) }
    LaunchedEffect(shot.id, modelActions?.chapterRevision) {
        val loader = modelActions?.loadSummary
        if (loader != null) {
            loader(shot).fold(
                onSuccess = {
                    imageSummary = it
                    profileId = it.profileId
                },
                onFailure = { modelReadFailed = true }
            )
        } else {
            modelActions?.load(shot)?.fold(
                onSuccess = { profileId = it },
                onFailure = { modelReadFailed = true }
            )
        }
    }
    val activeMode = imageSummary?.mode ?: ShotImageMode.TEXT_TO_IMAGE
    val modeStatusText = when {
        modelReadFailed -> "无法读取本镜模式"
        imageSummary == null -> "读取中…"
        activeMode == ShotImageMode.TEXT_TO_IMAGE ->
            if (imageSummary?.hasCustomPrompt == true) "自定义提示词 · 不发参考图" else "跟随分镜描述 · 不发参考图"
        else -> {
            val refs = imageSummary?.manualReferenceCount ?: 0
            val auto = imageSummary?.includeAutomatic == true
            val refText = when {
                refs == 0 && !auto -> "未选参考图，需先添加"
                refs > 0 && auto -> "手选 $refs 张 + 自动补图"
                refs > 0 -> "手选 $refs 张"
                else -> "自动补图"
            }
            if (imageSummary?.hasCustomPrompt == true) "$refText · 自定义提示词" else refText
        }
    }
    val i2iMissingRefs = activeMode == ShotImageMode.IMAGE_TO_IMAGE &&
        imageSummary != null &&
        imageSummary?.manualReferenceCount == 0 &&
        imageSummary?.includeAutomatic == false
    val selected = modelActions?.models?.firstOrNull { it.id == profileId }
    val defaultModel = projectModelOverride.ifBlank { projectImageOverride.ifBlank { "默认模型" } }
    val modelLabel = when {
        modelReadFailed -> null
        profileId == null -> null
        profileId == "" -> defaultModel
        selected?.configured == true -> selected.model.ifBlank { selected.name }
        else -> null
    }
    val isBusy = when (shot.status) {
        ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING -> true
        else -> "keyframe:${shot.id}" in busyShotActions
    }
    val canMoveUp = fullIndex > 0
    val canMoveDown = fullIndex in 0 until shots.lastIndex
    val isShotLocked = shot.id in lockedShotIds
    val isLockBusy = "lock:${shot.id}" in busyShotActions
    val shotReviewNotes = episodeReviewNotes.filter { it.shotId == shot.id }
    val shotHasBusyAction = busyShotActions.any { it.endsWith(":${shot.id}") }
    var hasKeyframe by remember(shot.id, shot.keyframeLocalPath) { mutableStateOf(false) }
    LaunchedEffect(
        shot.id,
        shot.keyframeLocalPath,
        shot.status,
        shotHasBusyAction
    ) {
        hasKeyframe = withContext(Dispatchers.IO) {
            shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).isFile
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
                    text = shot.scale.label,
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (resolvedContinuity?.shotPriorityTier == ShotPriorityTier.KEY_SHOT) {
                    Text(
                        text = "核心镜",
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.AccentSoftBg)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
                val headerAngle = imageSummary?.cameraAngle ?: ShotCameraAngle.EYE_LEVEL
                if (headerAngle != ShotCameraAngle.EYE_LEVEL) {
                    Text(
                        text = headerAngle.label,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(HuangguoColors.SurfaceElevated)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                modifier = Modifier.testTag("shot_order_${shot.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ChipButton(
                    label = "上移",
                    selected = false,
                    enabled = canMoveUp && !isReorderingShots && !wave8Busy
                ) {
                    onReorderShot(selectedEpisodeId, shot.id, true)
                }
                ChipButton(
                    label = "下移",
                    selected = false,
                    enabled = canMoveDown && !isReorderingShots && !wave8Busy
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

        // Continuity V2 State Chips with Provenance Badge & Per-Shot Override Menu
        val v2States = resolvedContinuity?.activeStates.orEmpty()
        if (v2States.isNotEmpty() && resolvedContinuity != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                v2States.forEach { state ->
                    var menuExpanded by remember(shot.id, state.slotKey) { mutableStateOf(false) }
                    val isPinned = state.provenance.kind == StateProvenanceKind.SHOT_OVERRIDE_PIN ||
                        state.provenance.kind == StateProvenanceKind.LEGACY_MANUAL_ENTRY
                    val isPending = state.reviewStatus == ReviewStatus.PENDING_REVIEW
                    val badge = state.provenance.badgeLabel.ifBlank {
                        when (state.provenance.kind) {
                            StateProvenanceKind.SHOT_OVERRIDE_PIN,
                            StateProvenanceKind.LEGACY_MANUAL_ENTRY -> "手动锁"
                            StateProvenanceKind.CURRENT_EPISODE_EVENT ->
                                state.provenance.sourceShotIndex?.let { "第${it}镜触发" } ?: "本话触发"
                            StateProvenanceKind.INHERITED_PREV_EPISODE ->
                                "承接第${state.provenance.sourceEpisodeNumber}话"
                            StateProvenanceKind.ARC_BASELINE ->
                                "第${state.provenance.sourceEpisodeNumber}话基线"
                        }
                    }
                    val chipText = buildString {
                        if (state.subjectName.isNotBlank() && state.subjectId != "GLOBAL") {
                            append(state.subjectName)
                            append("·")
                        }
                        append(state.visualTag.ifBlank { state.category.name })
                        append(" [")
                        append(badge)
                        if (isPending) append("·待确认")
                        append("]")
                    }
                    Box {
                        ChipButton(
                            label = chipText,
                            selected = isPinned,
                            enabled = onApplyContinuityOverride != null && !isBusy && !isShotLocked
                        ) {
                            menuExpanded = true
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("仅本镜忽略") },
                                onClick = {
                                    menuExpanded = false
                                    onApplyContinuityOverride?.invoke(
                                        ShotContinuityOverride(
                                            id = "ov_${shot.id}_${state.slotKey.hashCode().toUInt().toString(16)}_sup",
                                            projectId = shot.projectId,
                                            episodeId = shot.episodeId,
                                            episodeNumber = resolvedContinuity.episodeNumber,
                                            shotIndex = shot.shotIndex,
                                            slotKey = state.slotKey,
                                            action = ShotOverrideAction.SUPPRESS_THIS_SHOT
                                        )
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("从此镜解除") },
                                onClick = {
                                    menuExpanded = false
                                    onApplyContinuityOverride?.invoke(
                                        ShotContinuityOverride(
                                            id = "ov_${shot.id}_${state.slotKey.hashCode().toUInt().toString(16)}_clr",
                                            projectId = shot.projectId,
                                            episodeId = shot.episodeId,
                                            episodeNumber = resolvedContinuity.episodeNumber,
                                            shotIndex = shot.shotIndex,
                                            slotKey = state.slotKey,
                                            action = ShotOverrideAction.CLEAR_FROM_THIS_SHOT
                                        )
                                    )
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("锁定此状态") },
                                onClick = {
                                    menuExpanded = false
                                    onApplyContinuityOverride?.invoke(
                                        ShotContinuityOverride(
                                            id = "ov_${shot.id}_${state.slotKey.hashCode().toUInt().toString(16)}_pin",
                                            projectId = shot.projectId,
                                            episodeId = shot.episodeId,
                                            episodeNumber = resolvedContinuity.episodeNumber,
                                            shotIndex = shot.shotIndex,
                                            slotKey = state.slotKey,
                                            action = ShotOverrideAction.PIN_FROM_THIS_SHOT,
                                            pinnedCategory = state.category,
                                            pinnedSubjectId = state.subjectId,
                                            pinnedSubjectName = state.subjectName,
                                            pinnedSlotSuffix = state.slotSuffix,
                                            pinnedVisualTag = state.visualTag,
                                            pinnedNumericTier = state.numericTier,
                                            pinnedVariantId = state.variantId,
                                            pinnedScope = PersistenceScope.ARC
                                        )
                                    )
                                }
                            )
                            if (isPinned && state.provenance.sourceEventId.isNotBlank() && onRemoveContinuityOverride != null) {
                                DropdownMenuItem(
                                    text = { Text("移除本镜锁定") },
                                    onClick = {
                                        menuExpanded = false
                                        onRemoveContinuityOverride.invoke(state.provenance.sourceEventId)
                                    }
                                )
                            }
                        }
                    }
                }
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

        if (isBusy) {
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

        // Image mode selector row: keep text-to-image and image-to-image clearly separated.
        val canSwitchMode = !isBusy && !isShotLocked && !shotHasBusyAction && !wave8Busy &&
            !isReorderingShots && !switchingMode && modelActions?.selectMode != null && !modelReadFailed
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ShotImageMode.entries.forEach { mode ->
                ChipButton(
                    label = mode.label,
                    selected = activeMode == mode,
                    enabled = canSwitchMode
                ) {
                    val switcher = modelActions?.selectMode ?: return@ChipButton
                    if (activeMode == mode || switchingMode) return@ChipButton
                    switchingMode = true
                    scope.launch {
                        try {
                            switcher(shot, mode).fold(
                                onSuccess = { msg ->
                                    onStatusMessage(msg)
                                },
                                onFailure = { err ->
                                    onStatusMessage(err.message ?: "切换模式失败")
                                }
                            )
                        } finally {
                            switchingMode = false
                        }
                    }
                }
            }
            Text(
                text = modeStatusText,
                color = if (i2iMissingRefs || modelReadFailed) HuangguoColors.ErrorInk else HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        // Per-shot Korean webtoon direction strip: Angle / Rhythm / Lighting / Two-shot / Wardrobe / Bubble
        val activeAngle = imageSummary?.cameraAngle ?: ShotCameraAngle.EYE_LEVEL
        val activeRhythm = imageSummary?.panelRhythm ?: WebtoonPanelRhythm.STANDARD
        val activeLighting = imageSummary?.lightingPreset ?: WebtoonLightingPreset.AUTO
        val activeStaging = imageSummary?.twoShotStaging ?: TwoShotStaging.NONE
        val activeWardrobe = imageSummary?.wardrobeState ?: WardrobeDishevelment.NEAT
        val activeBubble = imageSummary?.bubbleStyle ?: WebtoonBubbleStyle.STANDARD
        val activeSfx = imageSummary?.sfxText.orEmpty()
        val canSwitchDirection = !isBusy && !isShotLocked && !shotHasBusyAction && !wave8Busy &&
            !isReorderingShots && !switchingDirection && modelActions?.selectDirection != null && !modelReadFailed
        var showAngleMenu by remember(shot.id) { mutableStateOf(false) }
        var showRhythmMenu by remember(shot.id) { mutableStateOf(false) }
        var showLightingMenu by remember(shot.id) { mutableStateOf(false) }
        var showStagingMenu by remember(shot.id) { mutableStateOf(false) }
        var showWardrobeMenu by remember(shot.id) { mutableStateOf(false) }
        var showBubbleMenu by remember(shot.id) { mutableStateOf(false) }
        fun updateDirection(
            newAngle: ShotCameraAngle = activeAngle,
            newRhythm: WebtoonPanelRhythm = activeRhythm,
            newLighting: WebtoonLightingPreset = activeLighting,
            newStaging: TwoShotStaging = activeStaging,
            newWardrobe: WardrobeDishevelment = activeWardrobe,
            newBubble: WebtoonBubbleStyle = activeBubble
        ) {
            val updater = modelActions?.selectDirection ?: return
            if (switchingDirection) return
            if (newAngle == activeAngle && newRhythm == activeRhythm && newLighting == activeLighting &&
                newStaging == activeStaging && newWardrobe == activeWardrobe && newBubble == activeBubble) return
            switchingDirection = true
            scope.launch {
                try {
                    updater(shot, newAngle, newRhythm, newLighting, newStaging, newWardrobe, newBubble).fold(
                        onSuccess = { msg -> onStatusMessage(msg) },
                        onFailure = { err -> onStatusMessage(err.message ?: "更新导演标签失败") }
                    )
                } finally {
                    switchingDirection = false
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                ChipButton(
                    label = "机位:${activeAngle.label}",
                    selected = activeAngle != ShotCameraAngle.EYE_LEVEL,
                    enabled = canSwitchDirection
                ) { showAngleMenu = true }
                DropdownMenu(
                    expanded = showAngleMenu,
                    onDismissRequest = { showAngleMenu = false }
                ) {
                    ShotCameraAngle.entries.forEach { angle ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (angle == activeAngle) "✓ ${angle.label}" else angle.label,
                                    fontWeight = if (angle == activeAngle) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showAngleMenu = false
                                updateDirection(newAngle = angle)
                            }
                        )
                    }
                }
            }
            Box {
                ChipButton(
                    label = "格高:${activeRhythm.shortBadge}",
                    selected = activeRhythm != WebtoonPanelRhythm.STANDARD,
                    enabled = canSwitchDirection
                ) { showRhythmMenu = true }
                DropdownMenu(
                    expanded = showRhythmMenu,
                    onDismissRequest = { showRhythmMenu = false }
                ) {
                    WebtoonPanelRhythm.entries.forEach { rhythm ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (rhythm == activeRhythm) "✓ ${rhythm.label}" else rhythm.label,
                                    fontWeight = if (rhythm == activeRhythm) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showRhythmMenu = false
                                updateDirection(newRhythm = rhythm)
                            }
                        )
                    }
                }
            }
            Box {
                ChipButton(
                    label = "光影:${activeLighting.shortBadge}",
                    selected = activeLighting != WebtoonLightingPreset.AUTO,
                    enabled = canSwitchDirection
                ) { showLightingMenu = true }
                DropdownMenu(
                    expanded = showLightingMenu,
                    onDismissRequest = { showLightingMenu = false }
                ) {
                    WebtoonLightingPreset.entries.forEach { preset ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (preset == activeLighting) "✓ ${preset.label}" else preset.label,
                                    fontWeight = if (preset == activeLighting) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showLightingMenu = false
                                updateDirection(newLighting = preset)
                            }
                        )
                    }
                }
            }
            Box {
                ChipButton(
                    label = "互动:${activeStaging.shortBadge}",
                    selected = activeStaging != TwoShotStaging.NONE,
                    enabled = canSwitchDirection
                ) { showStagingMenu = true }
                DropdownMenu(
                    expanded = showStagingMenu,
                    onDismissRequest = { showStagingMenu = false }
                ) {
                    TwoShotStaging.entries.forEach { staging ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (staging == activeStaging) "✓ ${staging.label}" else staging.label,
                                    fontWeight = if (staging == activeStaging) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showStagingMenu = false
                                updateDirection(newStaging = staging)
                            }
                        )
                    }
                }
            }
            Box {
                ChipButton(
                    label = "仪态:${activeWardrobe.shortBadge}",
                    selected = activeWardrobe != WardrobeDishevelment.NEAT,
                    enabled = canSwitchDirection
                ) { showWardrobeMenu = true }
                DropdownMenu(
                    expanded = showWardrobeMenu,
                    onDismissRequest = { showWardrobeMenu = false }
                ) {
                    WardrobeDishevelment.entries.forEach { state ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (state == activeWardrobe) "✓ ${state.label}" else state.label,
                                    fontWeight = if (state == activeWardrobe) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showWardrobeMenu = false
                                updateDirection(newWardrobe = state)
                            }
                        )
                    }
                }
            }
            Box {
                ChipButton(
                    label = "气泡:${activeBubble.shortBadge}",
                    selected = activeBubble != WebtoonBubbleStyle.STANDARD,
                    enabled = canSwitchDirection
                ) { showBubbleMenu = true }
                DropdownMenu(
                    expanded = showBubbleMenu,
                    onDismissRequest = { showBubbleMenu = false }
                ) {
                    WebtoonBubbleStyle.entries.forEach { style ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (style == activeBubble) "✓ ${style.label}" else style.label,
                                    fontWeight = if (style == activeBubble) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            onClick = {
                                showBubbleMenu = false
                                updateDirection(newBubble = style)
                            }
                        )
                    }
                }
            }
            if (activeSfx.isNotBlank()) {
                Text(
                    text = "音效:$activeSfx",
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.AccentSoftBg)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        // Keyframe Thumbnail + Effective Visual Prompt
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (hasKeyframe) {
                AsyncImage(
                    model = File(shot.keyframeLocalPath),
                    contentDescription = "分镜图预览",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .width(56.dp)
                        .height(96.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val customPreview = imageSummary?.takeIf { it.hasCustomPrompt }?.customPromptPreview.orEmpty()
                if (customPreview.isNotBlank()) {
                    Text(
                        text = "当前生效（${activeMode.label}自定义提示词）",
                        color = HuangguoColors.MangoGold,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = customPreview,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (shot.visualPrompt.isNotBlank() && shot.visualPrompt != customPreview) {
                        Text(
                            text = "分镜原文：${shot.visualPrompt}",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Text(
                        text = shot.visualPrompt,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        // Narration & Dialogue (comic text strips)
        if (shot.narration.isNotBlank()) {
            Text(
                text = "旁白：${shot.narration}",
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
        if (shot.dialogue.isNotBlank()) {
            Text(
                text = "台词：${shot.dialogue}",
                color = HuangguoColors.WarningInk,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }

        ShotImageModelRow(
            shot = shot, actions = modelActions, profileId = profileId, readFailed = modelReadFailed,
            defaultModel = defaultModel, defaultProvider = projectImageOverride,
            enabled = !isBusy && !isShotLocked && !shotHasBusyAction && !wave8Busy && !isReorderingShots,
            onSelected = { profileId = it }, onStatusMessage = onStatusMessage
        )

        if (shot.errorMessage.isNotBlank()) {
            Text(
                text = "提示：${shot.errorMessage}",
                color = HuangguoColors.ErrorInk,
                fontSize = 11.sp
            )
        }

        ShotAdvancedActionsAndDrawersSection(
            shot = shot,
            shots = shots,
            fullIndex = fullIndex,
            selectedEpisodeId = selectedEpisodeId,
            busyShotActions = busyShotActions,
            lockedShotIds = lockedShotIds,
            shotReviewNotes = shotReviewNotes,
            unresolvedShotNotes = unresolvedShotNotes,
            compiledPromptsByShot = compiledPromptsByShot,
            activeMode = activeMode,
            modelLabel = modelLabel,
            isBusy = isBusy,
            hasKeyframe = hasKeyframe,
            wave8MultiSelectMode = wave8MultiSelectMode,
            wave8Selection = wave8Selection,
            onToggleWave8SelectShot = onToggleWave8SelectShot,
            wave8Busy = wave8Busy || isReorderingShots,
            onWave8BusyChange = onWave8BusyChange,
            wave8Actions = wave8Actions,
            expandedPromptShotId = expandedPromptShotId,
            onToggleExpandedPrompt = onToggleExpandedPrompt,
            expandedReviewShotId = expandedReviewShotId,
            onToggleExpandedReview = onToggleExpandedReview,
            reviewNoteTagDraft = reviewNoteTagDraft,
            onReviewNoteTagDraftChange = onReviewNoteTagDraftChange,
            reviewNoteCommentDraft = reviewNoteCommentDraft,
            onReviewNoteCommentDraftChange = onReviewNoteCommentDraftChange,
            onDuplicateShot = onDuplicateShot,
            onAddReviewNote = onAddReviewNote,
            onToggleReviewNoteResolved = onToggleReviewNoteResolved,
            onDeleteReviewNote = onDeleteReviewNote,
            onPreviewShot = onPreviewShot,
            onGenerateKeyframe = onGenerateKeyframe,
            onEditShot = onEditShot,
            onPickLocalImage = onPickLocalImage,
            onDeleteShot = onDeleteShot,
            onCopyCompiledPrompt = onCopyCompiledPrompt,
            onStatusMessage = onStatusMessage,
            scope = scope
        )
    }
}
