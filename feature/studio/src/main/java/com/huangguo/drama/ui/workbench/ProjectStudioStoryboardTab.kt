package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot>,
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onOpenQueue: () -> Unit,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onRetryFailedShotsWithFallback: (suspend (episodeId: String) -> Result<Int>)? = null,
    lockedShotIds: Set<String>,
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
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
    estimateConfigKey: Any = Unit,
    projectImageOverride: String = "",
    projectModelOverride: String = "",
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    val episodeShots = remember(allShots, selectedEpisodeId) {
        allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex }
    }
    var modelRevision by remember(selectedEpisodeId) { mutableStateOf(0) }
    val estimateInputs = Triple(selectedEpisodeId, episodeShots.size,
        Triple(estimateConfigKey, wave8Actions.shotModels?.models, modelRevision))
    var estimate by remember(estimateInputs) { mutableStateOf<ProductionCostEstimate?>(null) }
    var estimating by remember(estimateInputs) { mutableStateOf(false) }
    LaunchedEffect(estimateInputs, estimating) {
        if (!estimating) return@LaunchedEffect
        try {
            val result = checkNotNull(onEstimateEpisodeCost)(selectedEpisodeId)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            estimate = result
            val costLabel = formatProductionCostCny(result.totalCostCny)
            val durationLabel = formatEstimatedDuration(result.estimatedSeconds)
            session.statusBanner = "漫画成本预估完成：$costLabel · 预计 $durationLabel"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.statusBanner = "出片成本预估失败：${e.message}"
        } finally {
            estimating = false
        }
    }
    StoryboardPipelineTab(
        onOpenQueue = onOpenQueue,
        onSaveEditedShot = onSaveEditedShot,
        onCreateShot = onCreateShot,
        projectImageOverride = projectImageOverride,
        projectModelOverride = projectModelOverride,
        project = project,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = episodeShots,
        projectShots = allShots,
        characters = characters,
        busyShotActions = session.busyShotActions,
        onSaveShot = onSaveShot,
        onDeleteShot = onDeleteShot,
        isBatchGenerating = selectedEpisodeId in session.batchGeneratingEpisodeIds,
        onBatchGenerate = storyboardWiringOnBatchGenerate(
            onBatchGenerateEpisode,
            scope,
            session,
        ),
        onGenerateKeyframe = storyboardWiringOnGenerateKeyframe(
            onGenerateKeyframe,
            scope,
            session,
        ),
        scenes = scenes,
        onUploadLocalImage = onUploadLocalImage,
        isReorderingShots = session.isReorderingShots,
        onReorderShot = storyboardWiringOnReorderShot(
            onReorderShot,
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
        onRetryFailedWithFallback = onRetryFailedShotsWithFallback?.let { fallbackRetrier ->
            storyboardWiringOnRetryFailed(
                fallbackRetrier,
                scope,
                session,
                useFallbackLabel = true,
            )
        },
        onEstimateEpisodeCost = {
            if (onEstimateEpisodeCost == null) {
                session.statusBanner = "未配置成本预估服务"
            } else {
                estimating = true
            }
        },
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
        onAddContinuityStateWithEndEpisode = storyboardWiringOnAddContinuityStateWithEndEpisode(
            project,
            wave3Actions,
            scope,
            session,
            selectedEpisodeId,
        ),
        onToggleContinuityStateActive = storyboardWiringOnToggleContinuityStateActive(
            wave3Actions,
            scope,
            session,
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
        onCompactContinuity = storyboardWiringOnCompactContinuity(
            project,
            wave3Actions,
            scope,
            session,
        ),
        onClearAutoContinuity = storyboardWiringOnClearAutoContinuity(
            project,
            wave3Actions,
            scope,
            session,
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
        wave8Actions = wave8Actions.copy(
            onSaveShotImage = wave8Actions.onSaveShotImage?.let { save ->
                { preview, edited ->
                    save(preview, edited).onSuccess {
                        session.compiledPromptsByShot = session.compiledPromptsByShot - preview.shot.id
                        modelRevision++
                    }
                }
            },
            onRestoreKeyframeVersion = wave8Actions.onRestoreKeyframeVersion?.let { restore ->
                { shotId, historyPath ->
                    restore(shotId, historyPath).onSuccess {
                        session.compiledPromptsByShot = session.compiledPromptsByShot - shotId
                        modelRevision++
                    }
                }
            },
            onGenerateShotCandidates = wave8Actions.onGenerateShotCandidates?.let { draw ->
                { shotId, count ->
                    draw(shotId, count).onSuccess {
                        session.compiledPromptsByShot = session.compiledPromptsByShot - shotId
                        modelRevision++
                    }
                }
            },
            onSetChapterImagePrompt = wave8Actions.onSetChapterImagePrompt?.let { apply ->
                { episodeId, ids, locked, prompt, source, targetMode ->
                    apply(episodeId, ids, locked, prompt, source, targetMode).onSuccess { modelRevision++ }
                }
            },
            shotModels = wave8Actions.shotModels?.let { models ->
                models.copy(
                    chapterRevision = modelRevision,
                    selectChapter = { episodeId, ids, locked, profileId, preserveAgnes ->
                        try {
                            models.selectChapter(episodeId, ids, locked, profileId, preserveAgnes)
                        } finally {
                            // Shot settings live outside Room. Refresh visible cards and invalidate the estimate.
                            modelRevision++
                        }
                    },
                    select = { shot, id ->
                        models.select(shot, id).onSuccess {
                            estimate = null
                            estimating = false
                        }
                    },
                    selectMode = models.selectMode?.let { changeMode ->
                        { shot, mode ->
                            changeMode(shot, mode).onSuccess { modelRevision++ }
                        }
                    },
                    selectChapterMode = models.selectChapterMode?.let { changeChapterMode ->
                        { episodeId, ids, locked, mode ->
                            try {
                                changeChapterMode(episodeId, ids, locked, mode)
                            } finally {
                                modelRevision++
                            }
                        }
                    },
                    selectDirection = models.selectDirection?.let { changeDirection ->
                        { shot, angle, rhythm, lighting, staging, wardrobe, bubble ->
                            changeDirection(shot, angle, rhythm, lighting, staging, wardrobe, bubble).onSuccess {
                                session.compiledPromptsByShot = session.compiledPromptsByShot - shot.id
                                modelRevision++
                            }
                        }
                    },
                    selectChapterLighting = models.selectChapterLighting?.let { changeChapterLighting ->
                        { episodeId, ids, locked, preset ->
                            try {
                                changeChapterLighting(episodeId, ids, locked, preset)
                            } finally {
                                session.compiledPromptsByShot = session.compiledPromptsByShot - ids
                                modelRevision++
                            }
                        }
                    },
                    autoOptimizeRhythm = models.autoOptimizeRhythm?.let { optimize ->
                        { episodeId, ids, locked ->
                            try {
                                optimize(episodeId, ids, locked)
                            } finally {
                                session.compiledPromptsByShot = session.compiledPromptsByShot - ids
                                modelRevision++
                            }
                        }
                    }
                )
            }
        ),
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
