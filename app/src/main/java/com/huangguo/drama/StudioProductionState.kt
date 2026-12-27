package com.huangguo.drama

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.ContinuityOrigin
import com.huangguo.drama.data.ContinuityStateStore
import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.StoryboardUndoRedoManager
import com.huangguo.drama.data.UndoRedoState
import com.huangguo.drama.data.analyzeProjectCharacterRelations
import com.huangguo.drama.data.continuityStore
import com.huangguo.drama.data.local.toEntity
import com.huangguo.drama.data.presetStore
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.workbench.ContinuityStateUiItem
import com.huangguo.drama.ui.workbench.ProjectStudioWave3Actions
import com.huangguo.drama.ui.workbench.PromptPresetUiItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun studioProductionActions(
    projectId: String,
    repository: DramaRepository,
    context: Context,
    eps: List<Episode>,
    chars: List<CharacterAsset>,
    shots: List<StoryboardShot>,
    undoRedoManager: StoryboardUndoRedoManager,
    episodeState: StudioEpisodeState,
    activeEpisodeId: String,
    availableStyleTemplates: List<Pair<String, String>>,
    onTemplateRefresh: () -> Unit,
): ProjectStudioWave3Actions {
    var wave3RefreshTick by remember(projectId) { mutableIntStateOf(0) }
    var wave3ContinuityItems by remember(projectId) { mutableStateOf<List<ContinuityStateUiItem>>(emptyList()) }
    var wave3ContinuityWarningCount by remember(projectId) { mutableIntStateOf(0) }
    var wave3ContinuityWarningSummary by remember(projectId) { mutableStateOf("") }
    var wave3PromptPresets by remember(projectId) { mutableStateOf<List<PromptPresetUiItem>>(emptyList()) }
    var wave3CharAnalyticsSummary by remember(projectId) { mutableStateOf("") }
    val undoRedoState = remember(activeEpisodeId, episodeState.undoVersion) {
        if (activeEpisodeId.isNotBlank()) {
            undoRedoManager.getState(activeEpisodeId)
        } else {
            UndoRedoState()
        }
    }

    LaunchedEffect(projectId, eps, wave3RefreshTick) {
        val (uiItems, warningCount, warningSummary, presetItems) = withContext(Dispatchers.IO) {
            val cStore = repository.continuityStore(File(context.filesDir, ContinuityStateStore.DEFAULT_SUBDIR))
            val epEntities = eps.sortedBy { it.episodeNumber }.map { it.toEntity() }
            val entries = cStore.listEntries(projectId)
            val warnings = cStore.detectContinuityWarnings(projectId, epEntities)
            val presets = repository.presetStore(context.filesDir).listAllPresets()

            val warningsByEntryId = warnings
                .filter { it.entryId != null }
                .groupBy { it.entryId!! }
            val warningsBySlot = warnings
                .filter { it.entryId == null && it.category != null && it.subjectName != null }
                .groupBy { it.category!! to it.subjectName!!.trim().lowercase() }

            val mappedItems = entries.map { entry ->
                val endEpisodeIndex = entry.endEpisodeIndex
                val directMatch = warningsByEntryId[entry.id]?.firstOrNull()
                val slotMatch = if (directMatch == null && entry.isActive) {
                    warningsBySlot[entry.category to entry.subjectName.trim().lowercase()]?.firstOrNull { warning ->
                        warning.episodeIndex >= entry.startEpisodeIndex &&
                            (endEpisodeIndex == null || warning.episodeIndex <= endEpisodeIndex)
                    }
                } else {
                    null
                }
                val matchedWarning = directMatch ?: slotMatch
                ContinuityStateUiItem(
                    id = entry.id,
                    category = mapContinuityCategoryToUi(entry.category),
                    subject = entry.subjectName,
                    description = entry.description,
                    startEpisodeIndex = entry.startEpisodeIndex,
                    endEpisodeIndex = entry.endEpisodeIndex,
                    isActive = entry.isActive,
                    isAuto = entry.origin == ContinuityOrigin.AUTO,
                    isWarning = matchedWarning != null,
                    warningMessage = matchedWarning?.detail.orEmpty()
                )
            }
            val summary = warnings.firstOrNull()?.let { "${it.title}：${it.detail}" }.orEmpty()
            Quad(mappedItems, warnings.size, summary, presets.map { it.toPresetUiItem() })
        }
        wave3ContinuityWarningCount = warningCount
        wave3ContinuityWarningSummary = warningSummary
        wave3ContinuityItems = uiItems
        wave3PromptPresets = presetItems
    }
    LaunchedEffect(projectId, eps, shots, chars, wave3RefreshTick) {
        kotlinx.coroutines.delay(150)
        wave3CharAnalyticsSummary = runCatchingCancellable {
            withContext(Dispatchers.IO) { repository.analyzeProjectCharacterRelations(projectId).summaryText }
        }.getOrDefault("")
    }
    return buildStudioWave3Actions(
        projectId = projectId,
        repository = repository,
        context = context,
        eps = eps,
        chars = chars,
        shots = shots,
        undoRedoManager = undoRedoManager,
        undoRedoState = undoRedoState,
        wave3ContinuityItems = wave3ContinuityItems,
        wave3ContinuityWarningCount = wave3ContinuityWarningCount,
        wave3ContinuityWarningSummary = wave3ContinuityWarningSummary,
        wave3PromptPresets = wave3PromptPresets,
        wave3CharAnalyticsSummary = wave3CharAnalyticsSummary,
        availableStyleTemplates = availableStyleTemplates,
        onWave3Refresh = { wave3RefreshTick++ },
        onTemplateRefresh = onTemplateRefresh,
        onUndoStateBump = { episodeState.undoVersion++ },
        wave5PromptLintSummary = episodeState.promptSummary,
        wave5PromptRiskyCount = episodeState.riskyCount,
        wave5PromptHighRiskCount = episodeState.highRiskCount,
        wave5PacingScore = episodeState.pacingScore,
        wave5PacingSummary = episodeState.pacingSummary,
        beginAnalysis = { kind, episode -> episodeState.beginAnalysis(kind, episode, activeEpisodeId) },
        onUpdatePromptLint = episodeState::updatePromptLint,
        onUpdatePacing = episodeState::updatePacing
    )
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
