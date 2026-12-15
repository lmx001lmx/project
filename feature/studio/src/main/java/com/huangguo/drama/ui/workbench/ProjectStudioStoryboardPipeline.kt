package com.huangguo.drama.ui.workbench

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun StoryboardPipelineTab(
    enableAutoLipSync: Boolean,
    onToggleAutoLipSync: () -> Unit,
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    characters: List<CharacterAsset>,
    videoConfigs: List<VideoModelConfig>,
    busyShotActions: Set<String>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShot: (String) -> Unit,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    takes: List<ShotTake>,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: (String) -> Unit,
    onExtractPrevTailFrame: (String) -> Unit,
    onGenerateShotAudio: (String) -> Unit,
    onApplyLipSync: (String) -> Unit,
    onUploadLocalImage: suspend (File) -> Result<String>,
    onAutoProduceEpisode: (String, Boolean) -> Unit,
    onSelectTake: (String, ShotTake) -> Unit,
    onEnqueueBackgroundBatch: (String) -> Unit,
    onEnqueueBackgroundProduction: (String) -> Unit = {},
    onUpdateShotLastFrame: (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    isReorderingShots: Boolean,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateShotSfxTransition: (shotId: String, sfxCue: String, transitionType: String) -> Unit,
    isOptimizingPacing: Boolean = false,
    isEstimatingCost: Boolean = false,
    productionCostEstimate: ProductionCostEstimate? = null,
    onRetryFailed: (episodeId: String) -> Unit = {},
    onEstimateEpisodeCost: (episodeId: String) -> Unit = {},
    isAutoProducingAll: Boolean = false,
    onAutoProduceAllEpisodes: () -> Unit = {},
    isInsertingShot: Boolean = false,
    onInsertStoryboardShot: (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Unit = { _, _, _, _, _ -> },
    onUpdateShotAssetBindings: (shotId: String, characterIds: List<String>, sceneId: String) -> Unit = { _, _, _ -> },
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (shotId: String) -> Unit = {},
    onDuplicateShot: (shotId: String) -> Unit = {},
    onBindLocalShotVideo: suspend (shotId: String, videoFile: File) -> Unit = { _, _ -> },
    onApplyPrevShotLastFrame: (shotId: String) -> Unit = {},
    onListShotTakes: (shotId: String) -> List<ShotTakeRecord> = { emptyList() },
    onRestoreShotTake: (shotId: String, takePath: String) -> Unit = { _, _ -> },
    compiledPromptsByShot: Map<String, CompiledPromptPreview> = emptyMap(),
    onPreviewCompiledPrompt: (shotId: String) -> Unit = {},
    episodeReviewNotes: List<ShotReviewNote> = emptyList(),
    onAddReviewNote: (shotId: String, tag: ReviewIssueTag, comment: String) -> Unit = { _, _, _ -> },
    onToggleReviewNoteResolved: (noteId: String, resolved: Boolean) -> Unit = { _, _ -> },
    onDeleteReviewNote: (noteId: String) -> Unit = {},
    episodeSnapshots: List<EpisodeSnapshot> = emptyList(),
    isSavingSnapshot: Boolean = false,
    isRestoringSnapshot: Boolean = false,
    onSaveSnapshot: (label: String) -> Unit = {},
    onRestoreSnapshot: (snapshotId: String) -> Unit = {},
    onDeleteSnapshot: (snapshotId: String) -> Unit = {},
    isBatchReplacing: Boolean = false,
    batchReplacePreview: BatchReplacePreview? = null,
    onPreviewBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onApplyBatchReplace: (episodeIdOrNull: String?, findText: String, replaceText: String, fieldScope: BatchReplaceFieldScope) -> Unit = { _, _, _, _ -> },
    onExtractShotFrameAtMs: (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Unit = { _, _, _ -> },
    continuityStates: List<ContinuityStateUiItem> = emptyList(),
    continuityWarningsCount: Int = 0,
    continuityWarningSummary: String = "",
    isExtractingContinuity: Boolean = false,
    onAddContinuityState: (ContinuityCategoryUi, String, String) -> Unit = { _, _, _ -> },
    onDeleteContinuityState: (String) -> Unit = {},
    onAutoExtractContinuity: () -> Unit = {},
    promptPresets: List<PromptPresetUiItem> = emptyList(),
    onApplyPresetToShot: (shotId: String, preset: PromptPresetUiItem) -> Unit = { _, _ -> },
    onApplyPresetToEpisode: (preset: PromptPresetUiItem) -> Unit = {},
    onSaveCustomPresetFromShot: (name: String, category: String, promptSnippet: String) -> Unit = { _, _, _ -> },
    onDeleteCustomPreset: ((presetId: String) -> Unit)? = null,
    onLoadShotTakes: (suspend (shotId: String) -> List<TakeCandidateInfo>)? = null,
    onSelectFinalTake: (suspend (shotId: String, takeId: String) -> Result<Unit>)? = null,
    onCleanupObsoleteTakes: (suspend (shotId: String, keepTakeId: String) -> Result<TakeCleanupReport>)? = null,
    canUndo: Boolean = false,
    canRedo: Boolean = false,
    undoCount: Int = 0,
    redoCount: Int = 0,
    nextUndoLabel: String = "",
    nextRedoLabel: String? = null,
    onUndoShotEdit: () -> Unit = {},
    onRedoShotEdit: () -> Unit = {},
    promptLintSummary: String = "",
    promptRiskyShotCount: Int = 0,
    promptHighRiskCount: Int = 0,
    pacingScore: Int? = null,
    pacingSummary: String = "",
    onRunPromptLint: () -> Unit = {},
    onAutoSanitizePrompts: () -> Unit = {},
    onAnalyzePacing: () -> Unit = {},
    onAutoOptimizePacing: () -> Unit = {},
    onStatusMessage: (String) -> Unit = {},
    onPreviewShot: (shotId: String, shotNumber: Int, videoPath: String) -> Unit,
    onSpeakDialogue: (String) -> Unit,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    highlightShotId: String? = null,
    onConsumedHighlightShot: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null,
    projectVideoOverride: String = "",
    projectModelOverride: String = ""
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var showSourceNovelText by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var dialogError by remember(editingShot) { mutableStateOf<String?>(null) }
    var newShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var creatingShot by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingLastFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var lastFrameUrlDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var showInsertShotPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var newShotVisualPrompt by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotNarration by remember(selectedEpisodeId) { mutableStateOf("") }
    var newShotDialogue by remember(selectedEpisodeId) { mutableStateOf("") }
    var shotStatusFilter by remember(selectedEpisodeId) { mutableStateOf("ALL") }
    var wave8MultiSelectMode by remember(selectedEpisodeId) { mutableStateOf(false) }
    var wave8Selection by remember(selectedEpisodeId) { mutableStateOf(Wave8StoryboardSelectionState()) }
    var wave8Busy by remember(selectedEpisodeId) { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioPlayback = remember { StoryboardShotAudioPlaybackController(scope) }
    DisposableEffect(selectedEpisodeId) {
        onDispose {
            audioPlayback.dispose()
        }
    }
    val listState = rememberLazyListState()
    var highlightedShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var pendingAudioShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    val shotAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingAudioShotId
        pendingAudioShotId = null
        if (uri != null && !targetShotId.isNullOrBlank()) {
            scope.launch {
                wave8Busy = true
                try {
                    val ext = withContext(Dispatchers.IO) {
                        inferAudioExtensionFromMimeType(context.contentResolver.getType(uri))
                    }
                    cacheStudioMedia(context, uri, "shot_audio_", ext, StudioMediaLimit.AUDIO).useStagedMedia { copied ->
                        wave8Actions.onImportShotAudio(targetShotId, copied)
                            .onSuccess { onStatusMessage("已为该分镜导入自定义音频") }
                            .onFailure { onStatusMessage("导入音频失败：${it.message ?: "未知错误"}") }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("导入音频失败：${e.message ?: "未知错误"}")
                } finally {
                    wave8Busy = false
                }
            }
        }
    }
    var expandedTakesShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var expandedPromptShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var showSnapshotsPanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var snapshotLabelDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var showBatchReplacePanel by remember(selectedEpisodeId) { mutableStateOf(false) }
    var batchFindText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceText by remember(selectedEpisodeId) { mutableStateOf("") }
    var batchReplaceScope by remember(selectedEpisodeId) { mutableStateOf(BatchReplaceFieldScope.ALL) }
    var batchReplaceWholeBook by remember(selectedEpisodeId) { mutableStateOf(false) }
    var showAdvancedDirectorTools by remember(selectedEpisodeId) { mutableStateOf(false) }
    var expandedReviewShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var reviewNoteTagDraft by remember(selectedEpisodeId) { mutableStateOf(ReviewIssueTag.entries.first()) }
    var reviewNoteCommentDraft by remember(selectedEpisodeId) { mutableStateOf("") }
    var expandedExtractFrameShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var extractFrameMsDraft by remember(selectedEpisodeId) { mutableStateOf("1500") }
    var pendingVideoShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var isCopyingShotVideo by remember(selectedEpisodeId) { mutableStateOf(false) }
    var abCompareShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var abCompareCandidates by remember(selectedEpisodeId) { mutableStateOf<List<TakeCandidateInfo>>(emptyList()) }
    var isLoadingAbTakes by remember(selectedEpisodeId) { mutableStateOf(false) }
    var selectedPresetShotId by remember(selectedEpisodeId) { mutableStateOf(shots.firstOrNull()?.id) }
    val clipboardManager = LocalClipboardManager.current


    val shotVideoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val targetShotId = pendingVideoShotId
        pendingVideoShotId = null
        if (uri != null && targetShotId != null && !isCopyingShotVideo) {
            scope.launch {
                isCopyingShotVideo = true
                try {
                    cacheStudioMedia(context, uri, "local_shot_", ".mp4", StudioMediaLimit.VIDEO).useStagedMedia {
                        onBindLocalShotVideo(targetShotId, it)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地视频文件失败：${e.message ?: "未知错误"}")
                } finally {
                    isCopyingShotVideo = false
                }
            }
        }
    }

    val unresolvedReviewShotIds = remember(episodeReviewNotes) {
        episodeReviewNotes.filter { !it.resolved }.map { it.shotId }.toSet()
    }
    val filteredShots = remember(shots, shotStatusFilter, lockedShotIds, unresolvedReviewShotIds) {
        when (shotStatusFilter) {
            "PENDING" -> shots.filter { it.status != ShotStatus.COMPLETED }
            "FAILED" -> shots.filter { it.status == ShotStatus.FAILED }
            "LOCKED" -> shots.filter { it.id in lockedShotIds }
            "NEEDS_REVIEW" -> shots.filter { it.id in unresolvedReviewShotIds }
            else -> shots
        }
    }

    LaunchedEffect(highlightedShotId) {
        val activeId = highlightedShotId ?: return@LaunchedEffect
        delay(2500L)
        if (highlightedShotId == activeId) {
            highlightedShotId = null
        }
    }

    LaunchedEffect(highlightShotId, shots) {
        val targetId = highlightShotId ?: return@LaunchedEffect
        if (shots.none { it.id == targetId }) return@LaunchedEffect

        val wasFilteredOut = filteredShots.none { it.id == targetId }
        val effectiveShots = if (wasFilteredOut) {
            shotStatusFilter = "ALL"
            shots
        } else {
            filteredShots
        }
        val shotPos = effectiveShots.indexOfFirst { it.id == targetId }
        if (shotPos >= 0) {
            var headerCount = 0
            if (episodes.isNotEmpty()) {
                headerCount += 2
                if (showSnapshotsPanel) headerCount += 1
                if (showBatchReplacePanel) headerCount += 1
            }
            if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) headerCount += 1
            if (selectedEpisodeId.isNotBlank()) headerCount += 1
            if (currentEp != null || selectedEpisodeId.isNotBlank()) headerCount += 1

            highlightedShotId = targetId
            if (wasFilteredOut) {
                delay(50L)
            }
            runCatching {
                listState.animateScrollToItem(headerCount + shotPos)
            }
            onConsumedHighlightShot()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Episode Picker Strip + Quick Search + Jump to First Unexported
            if (episodes.isNotEmpty()) {
                storyboardEpisodeToolsSection(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById,
                    shotStatusFilter = shotStatusFilter,
                    onShotStatusFilterChange = { shotStatusFilter = it },
                    unresolvedReviewShotIds = unresolvedReviewShotIds,
                    showSnapshotsPanel = showSnapshotsPanel,
                    onShowSnapshotsPanelChange = { showSnapshotsPanel = it },
                    episodeSnapshots = episodeSnapshots,
                    snapshotLabelDraft = snapshotLabelDraft,
                    onSnapshotLabelDraftChange = { snapshotLabelDraft = it },
                    isSavingSnapshot = isSavingSnapshot,
                    isRestoringSnapshot = isRestoringSnapshot,
                    onSaveSnapshot = onSaveSnapshot,
                    onRestoreSnapshot = onRestoreSnapshot,
                    onDeleteSnapshot = onDeleteSnapshot,
                    showBatchReplacePanel = showBatchReplacePanel,
                    onShowBatchReplacePanelChange = { showBatchReplacePanel = it },
                    batchFindText = batchFindText,
                    onBatchFindTextChange = { batchFindText = it },
                    batchReplaceText = batchReplaceText,
                    onBatchReplaceTextChange = { batchReplaceText = it },
                    batchReplaceScope = batchReplaceScope,
                    onBatchReplaceScopeChange = { batchReplaceScope = it },
                    batchReplaceWholeBook = batchReplaceWholeBook,
                    onBatchReplaceWholeBookChange = { batchReplaceWholeBook = it },
                    isBatchReplacing = isBatchReplacing,
                    batchReplacePreview = batchReplacePreview,
                    onPreviewBatchReplace = onPreviewBatchReplace,
                    onApplyBatchReplace = onApplyBatchReplace
                )
            }

            if (currentEp != null && currentEp.sourceNovelText.isNotBlank()) {
                item(key = "source_novel_preview_${currentEp.id}") {
                    SourceNovelPreviewCard(
                        sourceNovelText = currentEp.sourceNovelText,
                        expanded = showSourceNovelText,
                        onToggleExpanded = { showSourceNovelText = !showSourceNovelText }
                    )
                }
            }

            // Primary Batch & Director Actions
            if (selectedEpisodeId.isNotBlank()) {
                item(key = "batch_actions_header") {
                    StoryboardBatchAndDirectorSection(
                        project = project,
                        episodes = episodes,
                        selectedEpisodeId = selectedEpisodeId,
                        currentEp = currentEp,
                        shots = shots,
                        episodeProgressById = episodeProgressById,
                        isBatchGenerating = isBatchGenerating,
                        onBatchGenerate = onBatchGenerate,
                        onStartCreateShot = { newShot ->
                            editingShot = newShot
                            newShotId = newShot.id
                        },
                        showInsertShotPanel = showInsertShotPanel,
                        onShowInsertShotPanelChange = { showInsertShotPanel = it },
                        newShotVisualPrompt = newShotVisualPrompt,
                        onNewShotVisualPromptChange = { newShotVisualPrompt = it },
                        newShotNarration = newShotNarration,
                        onNewShotNarrationChange = { newShotNarration = it },
                        newShotDialogue = newShotDialogue,
                        onNewShotDialogueChange = { newShotDialogue = it },
                        isInsertingShot = isInsertingShot,
                        onInsertStoryboardShot = onInsertStoryboardShot,
                        onRetryFailed = onRetryFailed,
                        productionCostEstimate = productionCostEstimate,
                        enableAutoLipSync = enableAutoLipSync,
                        isEstimatingCost = isEstimatingCost,
                        onEstimateEpisodeCost = onEstimateEpisodeCost,
                        isAutoProducingAll = isAutoProducingAll,
                        onAutoProduceAllEpisodes = onAutoProduceAllEpisodes,
                        onAutoProduceEpisode = onAutoProduceEpisode,
                        onEnqueueBackgroundProduction = onEnqueueBackgroundProduction,
                        onToggleAutoLipSync = onToggleAutoLipSync
                    )
                }
            }

            // P2 Progressive Disclosure: Collapsible Advanced Director Tools
            if (currentEp != null || selectedEpisodeId.isNotBlank()) {
                item(key = "advanced_director_tools_${selectedEpisodeId}") {
                    AdvancedDirectorToolsDisclosureCard(
                        expanded = showAdvancedDirectorTools,
                        onToggleExpanded = { showAdvancedDirectorTools = !showAdvancedDirectorTools },
                        currentEp = currentEp,
                        selectedEpisodeId = selectedEpisodeId,
                        shots = shots,
                        filteredShots = filteredShots,
                        videoConfigs = videoConfigs,
                        projectVideoOverride = projectVideoOverride,
                        projectModelOverride = projectModelOverride,
                        lockedShotIds = lockedShotIds,
                        selectedPresetShotId = selectedPresetShotId,
                        canUndo = canUndo,
                        canRedo = canRedo,
                        undoCount = undoCount,
                        redoCount = redoCount,
                        nextUndoLabel = nextUndoLabel,
                        nextRedoLabel = nextRedoLabel,
                        onUndoShotEdit = onUndoShotEdit,
                        onRedoShotEdit = onRedoShotEdit,
                        wave8MultiSelectMode = wave8MultiSelectMode,
                        onToggleWave8MultiSelectMode = { wave8MultiSelectMode = it },
                        wave8Selection = wave8Selection,
                        onWave8SelectionChange = { wave8Selection = it },
                        wave8Busy = wave8Busy,
                        onWave8BusyChange = { wave8Busy = it },
                        wave8Actions = wave8Actions,
                        onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                        continuityStates = continuityStates,
                        continuityWarningsCount = continuityWarningsCount,
                        continuityWarningSummary = continuityWarningSummary,
                        isExtractingContinuity = isExtractingContinuity,
                        onAddContinuityState = onAddContinuityState,
                        onDeleteContinuityState = onDeleteContinuityState,
                        onAutoExtractContinuity = onAutoExtractContinuity,
                        promptPresets = promptPresets,
                        onApplyPresetToShot = onApplyPresetToShot,
                        onApplyPresetToEpisode = onApplyPresetToEpisode,
                        onSaveCustomPresetFromShot = onSaveCustomPresetFromShot,
                        onDeleteCustomPreset = onDeleteCustomPreset,
                        promptLintSummary = promptLintSummary,
                        promptRiskyShotCount = promptRiskyShotCount,
                        promptHighRiskCount = promptHighRiskCount,
                        pacingScore = pacingScore,
                        pacingSummary = pacingSummary,
                        onRunPromptLint = onRunPromptLint,
                        onAutoSanitizePrompts = onAutoSanitizePrompts,
                        onAnalyzePacing = onAnalyzePacing,
                        onAutoOptimizePacing = onAutoOptimizePacing,
                        onStatusMessage = onStatusMessage,
                        scope = scope
                    )
                }
            }

            if (episodes.isEmpty()) {
                item(key = "empty_episodes_sb") {
                    Text(
                        text = "暂无剧集，请先前往「剧本拆解」生成分集与分镜",
                        color = HuangguoColors.TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            } else if (shots.isEmpty()) {
                item(key = "empty_shots_sb") {
                    Text(
                        text = "本集暂无分镜，点击上方「加镜头」添加分镜脚本",
                        color = HuangguoColors.TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            } else if (filteredShots.isEmpty()) {
                item(key = "empty_filtered_shots_sb") {
                    Text(
                        text = "当前筛选条件下暂无分镜",
                        color = HuangguoColors.TextMuted,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            }

            itemsIndexed(filteredShots, key = { _, it -> it.id }) { _, shot ->
                val fullIndex = shots.indexOfFirst { it.id == shot.id }
                StoryboardShotCard(
                    projectVideoOverride = projectVideoOverride,
                    projectModelOverride = projectModelOverride,
                    shot = shot,
                    shots = shots,
                    fullIndex = fullIndex,
                    selectedEpisodeId = selectedEpisodeId,
                    characters = characters,
                    scenes = scenes,
                    videoConfigs = videoConfigs,
                    takes = takes,
                    busyShotActions = busyShotActions,
                    lockedShotIds = lockedShotIds,
                    episodeReviewNotes = episodeReviewNotes,
                    compiledPromptsByShot = compiledPromptsByShot,
                    isHighlighted = highlightedShotId == shot.id,
                    isReorderingShots = isReorderingShots,
                    editingLastFrameShotId = editingLastFrameShotId,
                    lastFrameUrlDraft = lastFrameUrlDraft,
                    onEditingLastFrameShotIdChange = { editingLastFrameShotId = it },
                    onLastFrameUrlDraftChange = { lastFrameUrlDraft = it },
                    expandedTakesShotId = expandedTakesShotId,
                    onToggleExpandedTakes = { id ->
                        expandedTakesShotId = if (expandedTakesShotId == id) null else id
                    },
                    expandedPromptShotId = expandedPromptShotId,
                    onToggleExpandedPrompt = { id ->
                        if (expandedPromptShotId == id) {
                            expandedPromptShotId = null
                        } else {
                            expandedPromptShotId = id
                            onPreviewCompiledPrompt(id)
                        }
                    },
                    expandedReviewShotId = expandedReviewShotId,
                    onToggleExpandedReview = { id ->
                        expandedReviewShotId = if (expandedReviewShotId == id) null else id
                    },
                    reviewNoteTagDraft = reviewNoteTagDraft,
                    onReviewNoteTagDraftChange = { reviewNoteTagDraft = it },
                    reviewNoteCommentDraft = reviewNoteCommentDraft,
                    onReviewNoteCommentDraftChange = { reviewNoteCommentDraft = it },
                    expandedExtractFrameShotId = expandedExtractFrameShotId,
                    onToggleExpandedExtractFrame = { id ->
                        expandedExtractFrameShotId = if (expandedExtractFrameShotId == id) null else id
                    },
                    extractFrameMsDraft = extractFrameMsDraft,
                    onExtractFrameMsDraftChange = { extractFrameMsDraft = it },
                    playingAudioShotId = audioPlayback.playingAudioShotId,
                    onTogglePlayShotAudio = { shot -> audioPlayback.toggle(shot, onStatusMessage) },
                    wave8MultiSelectMode = wave8MultiSelectMode,
                    wave8Selection = wave8Selection,
                    onToggleWave8SelectShot = { id -> wave8Selection = wave8Selection.toggle(id) },
                    wave8Busy = wave8Busy,
                    onWave8BusyChange = { wave8Busy = it },
                    wave8Actions = wave8Actions,
                    isCopyingShotVideo = isCopyingShotVideo,
                    isLoadingAbTakes = isLoadingAbTakes,
                    abCompareShotId = abCompareShot?.id,
                    onRequestAbCompare = { target ->
                        selectedPresetShotId = target.id
                        val loader = onLoadShotTakes
                        if (loader == null) {
                            onStatusMessage("当前环境暂未接入 Take A/B 对比服务")
                        } else {
                            scope.launch {
                                isLoadingAbTakes = true
                                try {
                                    val list = loader(target.id)
                                    abCompareShot = target
                                    abCompareCandidates = list
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    onStatusMessage("加载候选 Take 失败：${e.message ?: "未知错误"}")
                                } finally {
                                    isLoadingAbTakes = false
                                }
                            }
                        }
                    },
                    onRequestImportCustomAudio = { id ->
                        pendingAudioShotId = id
                        shotAudioPicker.launch("audio/*")
                    },
                    onRequestImportLocalVideo = { id ->
                        pendingVideoShotId = id
                        shotVideoPicker.launch("video/*")
                    },
                    onSaveShot = onSaveShot,
                    onDeleteShot = onDeleteShot,
                    onGenerateShot = onGenerateShot,
                    onEditShot = { newShotId = null; editingShot = it },
                    onGenerateKeyframe = onGenerateKeyframe,
                    onExtractPrevTailFrame = onExtractPrevTailFrame,
                    onGenerateShotAudio = onGenerateShotAudio,
                    onApplyLipSync = onApplyLipSync,
                    onUpdateShotLastFrame = onUpdateShotLastFrame,
                    onReorderShot = onReorderShot,
                    onUpdateShotTimeline = onUpdateShotTimeline,
                    onUpdateShotSfxTransition = onUpdateShotSfxTransition,
                    onUpdateShotAssetBindings = onUpdateShotAssetBindings,
                    onToggleShotLocked = onToggleShotLocked,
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
                    onSpeakDialogue = onSpeakDialogue,
                    onCopyCompiledPrompt = { text, msg ->
                        clipboardManager.setText(text)
                        onStatusMessage(msg)
                    },
                    onStatusMessage = onStatusMessage,
                    scope = scope
                )
            }
        }

        abCompareShot?.let { targetShot ->
            StoryboardAbCompareDialogHost(
                targetShot = targetShot,
                candidates = abCompareCandidates,
                onCandidatesUpdated = { abCompareCandidates = it },
                onDismiss = {
                    abCompareShot = null
                    abCompareCandidates = emptyList()
                },
                onLoadShotTakes = onLoadShotTakes,
                onSelectFinalTake = onSelectFinalTake,
                onCleanupObsoleteTakes = onCleanupObsoleteTakes,
                onStatusMessage = onStatusMessage,
                scope = scope
            )
        }

        editingShot?.let { target ->
            EditShotDialog(
                shot = target,
                errorMessage = dialogError,
                saving = creatingShot,
                characters = characters,
                scenes = scenes,
                onUploadLocalImage = onUploadLocalImage,
                onDismiss = { if (!creatingShot) editingShot = null },
                onSave = { updated ->
                    if (newShotId != target.id && onSaveEditedShot != null) {
                        if (!creatingShot) scope.launch {
                            creatingShot = true
                            try {
                                onSaveEditedShot(target, updated).fold(
                                    onSuccess = { editingShot = null },
                                    onFailure = { dialogError = "保存失败：${it.message}" }
                                )
                            } finally {
                                creatingShot = false
                            }
                        }
                    } else if (newShotId != target.id || onCreateShot == null) {
                        onSaveShot(updated)
                        editingShot = null
                    } else if (!creatingShot) {
                        creatingShot = true
                        scope.launch {
                            try {
                                onCreateShot(updated).fold(
                                    onSuccess = {
                                        editingShot = null
                                        onStatusMessage("已新增分镜 #${it.shotIndex}")
                                    },
                                    onFailure = { onStatusMessage("新增失败：${it.message}") }
                                )
                            } finally {
                                creatingShot = false
                            }
                        }
                    }
                }
            )
        }
    }
}
