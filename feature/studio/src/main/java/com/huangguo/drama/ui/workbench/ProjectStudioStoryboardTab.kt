package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
internal fun ProjectStudioStoryboardTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onSpeakDialogue: (String) -> Unit,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onEnqueueBackgroundBatch: suspend (String) -> Unit = {},
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    lockedShotIds: Set<String>,
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<Any>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    highlightShotId: String? = null,
    onConsumedHighlightShot: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onEstimateEpisodeWithOptions: (suspend (String, Boolean) -> ProductionCostEstimate)? = null,
    onEnqueueProductionWithOptions: (suspend (String, Boolean) -> String)? = null,
    estimateConfigKey: Any = Unit,
    projectVideoOverride: String = "",
    projectModelOverride: String = "",
    onAutoLipSyncChange: ((Boolean) -> Unit)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    val episodeShots = remember(allShots, selectedEpisodeId) {
        allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex }
    }
    var estimate by remember(estimateInputs) { mutableStateOf<ProductionCostEstimate?>(null) }
    var estimating by remember(estimateInputs) { mutableStateOf(false) }
    LaunchedEffect(estimateInputs, estimating) {
        if (!estimating) return@LaunchedEffect
        try {
            val result = onEstimateEpisodeWithOptions?.invoke(selectedEpisodeId, enableAutoLipSync)
                ?: checkNotNull(onEstimateEpisodeCost)(selectedEpisodeId)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            estimate = result
            val costLabel = formatProductionCostCny(result.estimatedCostCny)
            val durationLabel = formatEstimatedDuration(result.estimatedDurationSeconds)
            session.statusBanner = "出片成本预估完成（${result.providerLabel}）：$costLabel · 预计 $durationLabel"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.statusBanner = "出片成本预估失败：${e.message}"
        } finally {
            estimating = false
        }
    }
    StoryboardPipelineTab(
        enableAutoLipSync = enableAutoLipSync,
        onToggleAutoLipSync = {
            if (onAutoLipSyncChange == null) localLipSync = !localLipSync else onAutoLipSyncChange(!enableAutoLipSync)
        },
        onSaveEditedShot = onSaveEditedShot,
        onCreateShot = onCreateShot,
        projectVideoOverride = projectVideoOverride,
        projectModelOverride = projectModelOverride,
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = episodeShots,
        characters = characters,
        busyShotActions = session.busyShotActions,
        onSaveShot = onSaveShot,
        onDeleteShot = onDeleteShot,
        onGenerateShot = storyboardWiringOnGenerateShot(
            onGenerateShotVideo,
            scope,
            session,
        ),
        isBatchGenerating = session.isBatchGenerating,
        onBatchGenerate = storyboardWiringOnBatchGenerate(
            onBatchGenerateEpisode,
            scope,
            session,
        ),
        takes = takes,
        onGenerateKeyframe = storyboardWiringOnGenerateKeyframe(
            onGenerateKeyframe,
            scope,
            session,
        ),
        onExtractPrevTailFrame = storyboardWiringOnExtractPrevTailFrame(
            onExtractPrevTailFrame,
            scope,
            session,
        ),
        onGenerateShotAudio = storyboardWiringOnGenerateShotAudio(
            onGenerateShotAudio,
            scope,
            session,
        ),
        onSelectTake = onSelectShotTake,
        scenes = scenes,
        onApplyLipSync = storyboardWiringOnApplyLipSync(
            onApplyLipSync,
            scope,
            session,
        ),
        onUploadLocalImage = onUploadLocalImage,
        onAutoProduceEpisode = { _, _ ->
            session.statusBanner = "当前版本专注 AI 漫画创作，请在漫画工坊生成漫画章节"
        },
        onEnqueueBackgroundBatch = storyboardWiringOnEnqueueBackgroundBatch(
            onEnqueueBackgroundBatch,
            scope,
            session,
        ),
        onEnqueueBackgroundProduction = storyboardWiringOnEnqueueBackgroundProduction(
            onEnqueueBackgroundProduction,
            scope,
            session,
            onEnqueueProductionWithOptions,
            enableAutoLipSync,
        ),
        onUpdateShotLastFrame = storyboardWiringOnUpdateShotLastFrame(
            onUpdateShotLastFrame,
            scope,
            session,
        ),
        isReorderingShots = session.isReorderingShots,
        onReorderShot = storyboardWiringOnReorderShot(
            onReorderShot,
            scope,
            session,
        ),
        onUpdateShotTimeline = storyboardWiringOnUpdateShotTimeline(
            onUpdateShotTimeline,
            scope,
            session,
        ),
        onUpdateShotSfxTransition = storyboardWiringOnUpdateShotSfxTransition(
            onUpdateShotSfxTransition,
            scope,
            session,
        ),
        isEstimatingCost = estimating,
        productionCostEstimate = estimate,
        onRetryFailed = storyboardWiringOnRetryFailed(
            onRetryFailedShots,
            scope,
            session,
        ),
        onEstimateEpisodeCost = {
            if (onEstimateEpisodeCost == null && onEstimateEpisodeWithOptions == null) {
                session.statusBanner = "未配置出片成本预估服务"
            } else {
                estimating = true
            }
        },
        isAutoProducingAll = session.isAutoProducingAll,
        onAutoProduceAllEpisodes = {
            session.statusBanner = "纯漫画工作台模式请前往「AI漫画工坊」批量生成章节漫画"
        },
        isInsertingShot = session.isInsertingShot,
        onInsertStoryboardShot = storyboardWiringOnInsertStoryboardShot(
            project,
            allShots,
            onSaveShot,
            onInsertStoryboardShot,
            scope,
            session,
        ),
        onUpdateShotAssetBindings = storyboardWiringOnUpdateShotAssetBindings(
            allShots,
            onSaveShot,
            onUpdateShotAssetBindings,
            scope,
            session,
        ),
        lockedShotIds = lockedShotIds,
        onToggleShotLocked = storyboardWiringOnToggleShotLocked(
            onToggleShotLocked,
            scope,
            session,
        ),
        onDuplicateShot = storyboardWiringOnDuplicateShot(
            onDuplicateShot,
            scope,
            session,
        ),
        onBindLocalShotVideo = storyboardWiringOnBindLocalShotVideo(
            onBindLocalShotVideo,
            session,
        ),
        onApplyPrevShotLastFrame = storyboardWiringOnApplyPrevShotLastFrame(
            onExtractPrevTailFrame,
            onApplyPrevShotLastFrame,
            scope,
            session,
        ),
        onListShotTakes = { shotId -> onListShotTakes?.invoke(shotId) ?: emptyList() },
        onRestoreShotTake = storyboardWiringOnRestoreShotTake(
            onRestoreShotTake,
            scope,
            session,
        ),
        compiledPromptsByShot = session.compiledPromptsByShot,
        onPreviewCompiledPrompt = storyboardWiringOnPreviewCompiledPrompt(
            project,
            onPreviewCompiledPrompt,
            scope,
            session,
        ),
        episodeReviewNotes = episodeState.episodeReviewNotes,
        onAddReviewNote = storyboardWiringOnAddReviewNote(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        onToggleReviewNoteResolved = storyboardWiringOnToggleReviewNoteResolved(
            wave2Actions,
            scope,
            session,
            episodeState,
        ),
        onDeleteReviewNote = storyboardWiringOnDeleteReviewNote(
            wave2Actions,
            scope,
            session,
            episodeState,
        ),
        episodeSnapshots = episodeState.episodeSnapshots,
        isSavingSnapshot = session.isSavingSnapshot,
        isRestoringSnapshot = session.isRestoringSnapshot,
        onSaveSnapshot = storyboardWiringOnSaveSnapshot(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        onRestoreSnapshot = storyboardWiringOnRestoreSnapshot(
            wave2Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onDeleteSnapshot = storyboardWiringOnDeleteSnapshot(
            wave2Actions,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        isBatchReplacing = session.isBatchReplacing,
        batchReplacePreview = episodeState.batchReplacePreview,
        onPreviewBatchReplace = storyboardWiringOnPreviewBatchReplace(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
        ),
        onApplyBatchReplace = storyboardWiringOnApplyBatchReplace(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
        ),
        onExtractShotFrameAtMs = storyboardWiringOnExtractShotFrameAtMs(
            wave2Actions,
            scope,
            session,
        ),
        onStatusMessage = { msg -> session.statusBanner = msg },
        onPreviewShot = storyboardWiringOnPreviewShot(
            episodeState,
        ),
        continuityStates = wave3Actions.continuityStates,
        continuityWarningsCount = wave3Actions.continuityWarningsCount,
        continuityWarningSummary = wave3Actions.continuityWarningSummary,
        isExtractingContinuity = session.isExtractingContinuity,
        onAddContinuityState = storyboardWiringOnAddContinuityState(
            project,
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onDeleteContinuityState = storyboardWiringOnDeleteContinuityState(
            wave3Actions,
            scope,
            session,
        ),
        onAutoExtractContinuity = storyboardWiringOnAutoExtractContinuity(
            project,
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        promptPresets = wave3Actions.promptPresets,
        onApplyPresetToShot = storyboardWiringOnApplyPresetToShot(
            wave3Actions,
            scope,
            session,
        ),
        onApplyPresetToEpisode = storyboardWiringOnApplyPresetToEpisode(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onSaveCustomPresetFromShot = storyboardWiringOnSaveCustomPresetFromShot(
            project,
            wave3Actions,
            scope,
            session,
        ),
        onDeleteCustomPreset = storyboardWiringOnDeleteCustomPreset(
            wave3Actions,
            scope,
            session,
        ),
        onLoadShotTakes = wave3Actions.onLoadShotTakes,
        onSelectFinalTake = wave3Actions.onSelectFinalTake,
        onCleanupObsoleteTakes = wave3Actions.onCleanupObsoleteTakes,
        canUndo = wave3Actions.canUndo,
        canRedo = wave3Actions.canRedo,
        undoCount = wave3Actions.undoCount,
        redoCount = wave3Actions.redoCount,
        nextUndoLabel = wave3Actions.nextUndoLabel,
        nextRedoLabel = wave3Actions.nextRedoLabel,
        onUndoShotEdit = storyboardWiringOnUndoShotEdit(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onRedoShotEdit = storyboardWiringOnRedoShotEdit(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        promptLintSummary = wave3Actions.promptLintSummary,
        promptRiskyShotCount = wave3Actions.promptRiskyShotCount,
        promptHighRiskCount = wave3Actions.promptHighRiskCount,
        pacingScore = wave3Actions.pacingScore,
        pacingSummary = wave3Actions.pacingSummary,
        onRunPromptLint = storyboardWiringOnRunPromptLint(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onAutoSanitizePrompts = storyboardWiringOnAutoSanitizePrompts(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onAnalyzePacing = storyboardWiringOnAnalyzePacing(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onAutoOptimizePacing = storyboardWiringOnAutoOptimizePacing(
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onSpeakDialogue = onSpeakDialogue,
        wave8Actions = wave8Actions,
        highlightShotId = highlightShotId,
        onConsumedHighlightShot = onConsumedHighlightShot,
    )

}

fun inferAudioExtensionFromMimeType(mimeType: String?): String {
    val normalized = mimeType?.trim()?.lowercase(Locale.US).orEmpty()
    return when {
        normalized.contains("mpeg") || normalized.contains("mp3") -> ".mp3"
        normalized.contains("mp4") || normalized.contains("m4a") || normalized.contains("aac") -> ".m4a"
        normalized.contains("ogg") || normalized.contains("opus") || normalized.contains("vorbis") -> ".ogg"
        normalized.contains("wav") || normalized.contains("wave") || normalized.contains("x-wav") -> ".wav"
        else -> ".wav"
    }
}
