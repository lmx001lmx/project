package com.huangguo.drama.ui.workbench

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.huangguo.drama.data.ChapterOpeningContinuityChoice
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeContinuityV2Bundle
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProofreadDialogueLine
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonRhythmAuditReport
import com.huangguo.drama.data.WebtoonRhythmAuditor
import com.huangguo.drama.data.WebtoonRhythmIssueKind
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun StoryboardPipelineTab(
    onOpenQueue: () -> Unit,
    project: DramaProject,
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    projectShots: List<StoryboardShot> = shots,
    characters: List<CharacterAsset>,
    busyShotActions: Set<String>,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    isBatchGenerating: Boolean,
    onBatchGenerate: (String) -> Unit,
    scenes: List<SceneAsset>,
    onGenerateKeyframe: (String) -> Unit,
    onUploadLocalImage: suspend (File) -> Result<String>,
    isReorderingShots: Boolean,
    onReorderShot: (episodeId: String, shotId: String, moveUp: Boolean) -> Unit,
    isEstimatingCost: Boolean = false,
    productionCostEstimate: ProductionCostEstimate? = null,
    onRetryFailed: (episodeId: String) -> Unit = {},
    onRetryFailedWithFallback: ((episodeId: String) -> Unit)? = null,
    onEstimateEpisodeCost: (episodeId: String) -> Unit = {},
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (shotId: String) -> Unit = {},
    onDuplicateShot: (shotId: String) -> Unit = {},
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
    continuityStates: List<ContinuityStateUiItem> = emptyList(),
    continuityWarningsCount: Int = 0,
    continuityWarningSummary: String = "",
    isExtractingContinuity: Boolean = false,
    onAddContinuityState: (ContinuityCategoryUi, String, String) -> Unit = { _, _, _ -> },
    onAddContinuityStateWithEndEpisode: ((ContinuityCategoryUi, String, String, Int?) -> Unit)? = null,
    onToggleContinuityStateActive: ((String, Boolean) -> Unit)? = null,
    onDeleteContinuityState: (String) -> Unit = {},
    onAutoExtractContinuity: () -> Unit = {},
    onCompactContinuity: (() -> Unit)? = null,
    onClearAutoContinuity: (() -> Unit)? = null,
    promptPresets: List<PromptPresetUiItem> = emptyList(),
    onApplyPresetToShot: (shotId: String, preset: PromptPresetUiItem) -> Unit = { _, _ -> },
    onApplyPresetToEpisode: (preset: PromptPresetUiItem) -> Unit = {},
    onSaveCustomPresetFromShot: (name: String, category: String, promptSnippet: String) -> Unit = { _, _, _ -> },
    onDeleteCustomPreset: ((presetId: String) -> Unit)? = null,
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
    onPreviewShot: (shotId: String, shotNumber: Int, imagePath: String) -> Unit,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    highlightShotId: String? = null,
    onConsumedHighlightShot: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null,
    projectImageOverride: String = "",
    projectModelOverride: String = ""
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var showSourceNovelText by remember(selectedEpisodeId) { mutableStateOf(false) }
    var editingShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    var dialogError by remember(editingShot) { mutableStateOf<String?>(null) }
    var newShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var creatingShot by remember(selectedEpisodeId) { mutableStateOf(false) }
    var shotStatusFilter by remember(selectedEpisodeId) { mutableStateOf("ALL") }
    var reviewQuickFilter by remember(selectedEpisodeId) { mutableStateOf(StoryboardReviewQuickFilter.ALL) }
    var reviewSceneFilterId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    var showBatchSceneDirectorDialog by remember(selectedEpisodeId) { mutableStateOf(false) }
    var wave8MultiSelectMode by remember(selectedEpisodeId) { mutableStateOf(false) }
    var wave8Selection by remember(selectedEpisodeId) { mutableStateOf(Wave8StoryboardSelectionState()) }
    var wave8Busy by remember(selectedEpisodeId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val continuityV2 = wave8Actions.continuityV2
    var continuityV2Revision by remember(project.id, selectedEpisodeId) { mutableStateOf(0) }
    var episodeContinuityV2 by remember(project.id, selectedEpisodeId) { mutableStateOf<EpisodeContinuityV2Bundle?>(null) }
    var foreshadowings by remember(project.id) { mutableStateOf<List<ForeshadowingEntry>>(emptyList()) }
    var proofreadLines by remember(project.id, selectedEpisodeId) { mutableStateOf<List<ProofreadDialogueLine>?>(null) }
    val shotsContinuitySignature = remember(shots, selectedEpisodeId) {
        shots.filter { it.episodeId == selectedEpisodeId }
            .map { listOf(it.id, it.shotIndex, it.sceneId, it.characterIds) }
    }
    LaunchedEffect(project.id, selectedEpisodeId, continuityV2?.revision, continuityV2Revision, shotsContinuitySignature) {
        val loader = continuityV2?.loadEpisodeBundle ?: return@LaunchedEffect
        if (project.id.isBlank() || selectedEpisodeId.isBlank()) return@LaunchedEffect
        loader(project.id, selectedEpisodeId)
            .onSuccess { bundle -> episodeContinuityV2 = bundle }
            .onFailure { err -> onStatusMessage("加载连续性状态失败：${err.message ?: "未知错误"}") }
        continuityV2.loadForeshadowings?.invoke(project.id)
            ?.onSuccess { items -> foreshadowings = items }
            ?.onFailure { err -> onStatusMessage("加载伏笔账本失败：${err.message ?: "未知错误"}") }
    }
    val activeProofreadLines = proofreadLines
    if (activeProofreadLines != null && currentEp != null) {
        DialogueProofreadDialog(
            episodeNumber = currentEp.episodeNumber,
            lines = activeProofreadLines,
            onDismiss = { proofreadLines = null }
        )
    }
    val chapterIds = remember(shots, selectedEpisodeId) {
        shots.filter { it.episodeId == selectedEpisodeId }.mapTo(linkedSetOf()) { it.id }
    }
    val chapterLocked = chapterIds.isNotEmpty() && lockedShotIds.containsAll(chapterIds)
    val chapterIdle = currentEp != null && chapterIds.isNotEmpty() &&
        !wave8Busy && !isBatchGenerating && !isReorderingShots && !isRestoringSnapshot && !isBatchReplacing &&
        busyShotActions.none { it.substringAfter(':') in chapterIds }
    val chapterLockEnabled = chapterIdle && wave8Actions.onSetChapterLocked != null
    val modelActions = wave8Actions.shotModels
    val lockedInChapter = chapterIds.intersect(lockedShotIds)
    val editableCount = chapterIds.size - lockedInChapter.size
    val chapterSettingsEnabled = chapterIdle && !creatingShot && editableCount > 0 && !isEstimatingCost
    var showChapterModels by remember(selectedEpisodeId, chapterIds, lockedInChapter) { mutableStateOf(false) }
    if (showChapterModels && currentEp != null && modelActions != null) {
        ImageModelPickerDialog(
            title = "第${currentEp.episodeNumber}章 · 切换生图模型",
            description = buildString {
                append("选择后立即应用到本章 $editableCount 个未锁定分镜，包括筛选隐藏的分镜。")
                if (lockedInChapter.isNotEmpty()) append("跳过 ${lockedInChapter.size} 个已锁定分镜。")
                append("默认覆盖单镜模型设置，保留提示词、参考图和成图，不会自动生图。")
            },
            actions = modelActions, enabled = chapterSettingsEnabled,
            defaultLabel = listOf(projectImageOverride, projectModelOverride).filter { it.isNotBlank() }
                .distinct().joinToString(" · ").ifBlank { "默认绘图模型" },
            onDismiss = { showChapterModels = false },
            onSelect = { id, preserveAgnes ->
                modelActions.selectChapter(selectedEpisodeId, chapterIds, lockedInChapter, id, preserveAgnes)
            },
            onSaved = { _, message -> onStatusMessage(message) }
        )
    }
    val setChapterPrompt = wave8Actions.onSetChapterImagePrompt
    var chapterPromptDialogMode by remember(selectedEpisodeId) { mutableStateOf<ShotImageMode?>(null) }
    val activeChapterPromptMode = chapterPromptDialogMode
    if (activeChapterPromptMode != null && currentEp != null && setChapterPrompt != null) {
        ChapterImagePromptDialog(
            title = "第${currentEp.episodeNumber}章 · ${activeChapterPromptMode.label}提示词",
            target = ChapterPromptTarget(selectedEpisodeId, chapterIds, lockedInChapter),
            targetMode = activeChapterPromptMode,
            loadChapterModes = modelActions?.loadChapterModes,
            enabled = chapterSettingsEnabled, onApply = setChapterPrompt,
            onDismiss = { chapterPromptDialogMode = null },
            onSaved = { _, _, message -> onStatusMessage(message) }
        )
    }
    var confirmUnlock by remember(selectedEpisodeId, chapterIds, chapterLocked) { mutableStateOf(false) }
    fun setChapterLocked(locked: Boolean) {
        val update = wave8Actions.onSetChapterLocked ?: return
        val number = currentEp?.episodeNumber ?: return
        if (!chapterLockEnabled || wave8Busy) return
        wave8Busy = true
        scope.launch {
            try {
                update(selectedEpisodeId, chapterIds, locked).fold(
                    onSuccess = {
                        val action = if (locked) "已锁定定稿" else "已解锁"
                        onStatusMessage("第${number}章共 ${chapterIds.size} 镜，$action")
                    },
                    onFailure = { onStatusMessage(it.message ?: "更新本章定稿状态失败") }
                )
            } finally {
                wave8Busy = false
            }
        }
    }
    val selectChapterLighting = modelActions?.selectChapterLighting
    fun setChapterLightingPreset(preset: WebtoonLightingPreset) {
        val update = selectChapterLighting ?: return
        if (!chapterSettingsEnabled || wave8Busy) return
        wave8Busy = true
        scope.launch {
            try {
                update(selectedEpisodeId, chapterIds, lockedInChapter, preset).fold(
                    onSuccess = { message -> onStatusMessage(message) },
                    onFailure = { onStatusMessage(it.message ?: "整章套用顶通光影失败") }
                )
            } finally {
                wave8Busy = false
            }
        }
    }
    val selectChapterMode = modelActions?.selectChapterMode
    fun setChapterImageMode(mode: ShotImageMode) {
        val update = selectChapterMode ?: return
        if (!chapterSettingsEnabled || wave8Busy) return
        wave8Busy = true
        scope.launch {
            try {
                update(selectedEpisodeId, chapterIds, lockedInChapter, mode).fold(
                    onSuccess = { message -> onStatusMessage(message) },
                    onFailure = { onStatusMessage(it.message ?: "整章切换${mode.label}失败") }
                )
            } finally {
                wave8Busy = false
            }
        }
    }
    var chapterDirections by remember(selectedEpisodeId) { mutableStateOf<Map<String, ShotImageSettings>>(emptyMap()) }
    LaunchedEffect(selectedEpisodeId, shots, modelActions?.chapterRevision) {
        val loader = modelActions?.loadChapterDirections ?: return@LaunchedEffect
        if (selectedEpisodeId.isBlank() || shots.isEmpty()) {
            chapterDirections = emptyMap()
            return@LaunchedEffect
        }
        loader(selectedEpisodeId).onSuccess { chapterDirections = it }
    }
    val rhythmNamesById = remember(characters) {
        characters.associate { ch -> ch.id to (listOf(ch.name) + ch.aliases) }
    }
    val rhythmAuditReport = remember(shots, chapterDirections, rhythmNamesById) {
        WebtoonRhythmAuditor.audit(shots, chapterDirections, rhythmNamesById)
    }
    var rhythmAuditExpanded by remember(selectedEpisodeId) { mutableStateOf(false) }
    var showSceneAnchorDialog by remember(project.id) { mutableStateOf(false) }
    var sceneSpatialAnchors by remember(project.id) { mutableStateOf<List<SceneSpatialAnchor>>(emptyList()) }
    LaunchedEffect(project.id, showSceneAnchorDialog) {
        if (showSceneAnchorDialog) {
            continuityV2?.loadSceneSpatialAnchors?.invoke(project.id)?.onSuccess {
                sceneSpatialAnchors = it
            }
        }
    }
    val saveSceneAnchor = continuityV2?.onSaveSceneSpatialAnchor
    if (showSceneAnchorDialog && saveSceneAnchor != null) {
        SceneSpatialAnchorDialog(
            scenes = scenes,
            anchors = sceneSpatialAnchors,
            onSave = { anchor ->
                scope.launch {
                    saveSceneAnchor(project.id, anchor).onSuccess { next ->
                        sceneSpatialAnchors = next
                        onStatusMessage("已保存「${anchor.sceneName}」陈设与光源锚点")
                    }.onFailure {
                        onStatusMessage("保存场景锚点失败：${it.message ?: "未知错误"}")
                    }
                }
            },
            onDismiss = { showSceneAnchorDialog = false }
        )
    }
    val silentCandidates = remember(shots, chapterDirections) {
        WebtoonRhythmAuditor.buildSilentBreathingSuggestions(shots, chapterDirections)
    }
    val applySilentTrim = wave8Actions.onApplySilentBreathingTrim
    fun runSilentBreathingTrim() {
        val trimFn = applySilentTrim ?: return
        if (!chapterSettingsEnabled || wave8Busy || silentCandidates.isEmpty()) return
        wave8Busy = true
        scope.launch {
            try {
                trimFn(selectedEpisodeId, silentCandidates.map { it.shotId }).fold(
                    onSuccess = { count ->
                        onStatusMessage(if (count > 0) "已安全静默化 $count 个呼吸格（长段核心对白已保留）" else "暂无可安全静默化的短旁白/叹词格")
                        modelActions?.loadChapterDirections?.invoke(selectedEpisodeId)?.onSuccess { chapterDirections = it }
                    },
                    onFailure = { onStatusMessage(it.message ?: "静音呼吸格精简失败") }
                )
            } finally {
                wave8Busy = false
            }
        }
    }
    val autoOptimizeRhythm = modelActions?.autoOptimizeRhythm
    fun runAutoOptimizeRhythm() {
        val optimize = autoOptimizeRhythm ?: return
        if (!chapterSettingsEnabled || wave8Busy) return
        wave8Busy = true
        scope.launch {
            try {
                optimize(selectedEpisodeId, chapterIds, lockedInChapter).fold(
                    onSuccess = { msg -> onStatusMessage(msg) },
                    onFailure = { onStatusMessage(it.message ?: "条漫节奏一键破局失败") }
                )
            } finally {
                wave8Busy = false
            }
        }
    }
    if (confirmUnlock) {
        AlertDialog(
            onDismissRequest = { confirmUnlock = false },
            title = { Text("解锁本章全部分镜？") },
            text = { Text("第${currentEp?.episodeNumber}章的 ${chapterIds.size} 个分镜将允许修改和重新生成，包括此前单独锁定的分镜。") },
            confirmButton = {
                TextButton(enabled = chapterLockEnabled, onClick = {
                    confirmUnlock = false
                    setChapterLocked(false)
                }) { Text("全部解锁") }
            },
            dismissButton = { TextButton(onClick = { confirmUnlock = false }) { Text("取消") } }
        )
    }
    val listState = rememberLazyListState()
    var highlightedShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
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
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    var pendingLocalImageShot by remember(selectedEpisodeId) { mutableStateOf<StoryboardShot?>(null) }
    val shotLocalImagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val target = pendingLocalImageShot
        pendingLocalImageShot = null
        if (uri != null && target != null) {
            scope.launch {
                try {
                    val copied = persistStudioMedia(context, uri, "picked_frame_", ".jpg", StudioMediaLimit.IMAGE)
                    val updated = target.copy(
                        keyframeLocalPath = copied.absolutePath,
                        status = ShotStatus.COMPLETED,
                        progressPercent = 100,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis()
                    )
                    if (onSaveEditedShot != null) {
                        onSaveEditedShot(target, updated).fold(
                            onSuccess = { onStatusMessage("镜 #${target.shotIndex} 已添加本地图片") },
                            onFailure = { onStatusMessage("镜 #${target.shotIndex} 保存本地图片失败：${it.message ?: "未知错误"}") }
                        )
                    } else {
                        onSaveShot(updated)
                        onStatusMessage("镜 #${target.shotIndex} 已添加本地图片")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地图片失败：${e.message ?: "未知错误"}")
                }
            }
        }
    }

    val unresolvedReviewShotIds = remember(episodeReviewNotes) {
        episodeReviewNotes.filter { !it.resolved }.map { it.shotId }.toSet()
    }
    val reviewProfiles = remember(modelActions?.models) {
        modelActions?.models.orEmpty().associateBy { it.id }
    }
    val filteredShots = remember(
        shots, shotStatusFilter, lockedShotIds, unresolvedReviewShotIds,
        reviewQuickFilter, reviewSceneFilterId, chapterDirections, reviewProfiles
    ) {
        val statusFiltered = when (shotStatusFilter) {
            "PENDING" -> shots.filter { it.status != ShotStatus.COMPLETED }
            "FAILED" -> shots.filter { it.status == ShotStatus.FAILED }
            "LOCKED" -> shots.filter { it.id in lockedShotIds }
            "NEEDS_REVIEW" -> shots.filter { it.id in unresolvedReviewShotIds }
            else -> shots
        }
        filterShotsForReview(
            shots = statusFiltered,
            quickFilter = reviewQuickFilter,
            sceneFilterId = reviewSceneFilterId,
            directions = chapterDirections,
            profiles = reviewProfiles
        )
    }
    if (showBatchSceneDirectorDialog && wave8Actions.onBatchApplySceneDirection != null && selectedEpisodeId.isNotBlank()) {
        val batchTargets = remember(shots, filteredShots, wave8Selection) {
            if (wave8Selection.selectionCount > 0) {
                shots.filter { wave8Selection.isSelected(it.id) }
            } else {
                filteredShots
            }
        }
        BatchSceneDirectorDialog(
            targetShots = batchTargets,
            busy = wave8Busy,
            lockedShotIds = lockedShotIds,
            onDismiss = { showBatchSceneDirectorDialog = false },
            onApply = applyHandler@{ copyFromId, lighting, aspect, chainPrev, applyProgression ->
                if (wave8Busy) return@applyHandler
                wave8Busy = true
                scope.launch {
                    try {
                        wave8Actions.onBatchApplySceneDirection.invoke(
                            selectedEpisodeId,
                            batchTargets.map { it.id },
                            copyFromId,
                            lighting,
                            aspect,
                            chainPrev,
                            applyProgression
                        ).fold(
                            onSuccess = { msg ->
                                showBatchSceneDirectorDialog = false
                                modelActions?.loadChapterDirections?.invoke(selectedEpisodeId)
                                    ?.onSuccess { chapterDirections = it }
                                onStatusMessage(msg)
                            },
                            onFailure = { err ->
                                onStatusMessage(err.message ?: "同场批量导演配置失败")
                            }
                        )
                    } finally {
                        wave8Busy = false
                    }
                }
            },
            onApplyWithUndressing = wave8Actions.onBatchApplySceneDirectionWithUndress?.let { applyUndress ->
                undressHandler@{ copyFromId, lighting, aspect, chainPrev, applyProgression, includeUndressing ->
                    if (wave8Busy) return@undressHandler
                    wave8Busy = true
                    scope.launch {
                        try {
                            applyUndress(
                                selectedEpisodeId,
                                batchTargets.map { it.id },
                                copyFromId,
                                lighting,
                                aspect,
                                chainPrev,
                                applyProgression,
                                includeUndressing
                            ).fold(
                                onSuccess = { msg ->
                                    showBatchSceneDirectorDialog = false
                                    modelActions?.loadChapterDirections?.invoke(selectedEpisodeId)
                                        ?.onSuccess { chapterDirections = it }
                                    onStatusMessage(msg)
                                },
                                onFailure = { err ->
                                    onStatusMessage(err.message ?: "同场批量导演配置失败")
                                }
                            )
                        } finally {
                            wave8Busy = false
                        }
                    }
                }
            },
            onBatchRefineFaces = wave8Actions.onBatchRefineShotFaces?.let { batchRefiner ->
                refineBatchHandler@{
                    if (wave8Busy) return@refineBatchHandler
                    wave8Busy = true
                    scope.launch {
                        try {
                            batchRefiner(batchTargets.map { it.id }).fold(
                                onSuccess = { (ok, fail) ->
                                    showBatchSceneDirectorDialog = false
                                    onStatusMessage(
                                        if (fail == 0) "批量修脸完成：成功精修 $ok 镜"
                                        else "批量修脸完成：成功 $ok 镜，失败 $fail 镜"
                                    )
                                },
                                onFailure = { err -> onStatusMessage(err.message ?: "批量修脸失败") }
                            )
                        } finally {
                            wave8Busy = false
                        }
                    }
                }
            }
        )
    }
    var viewMode by remember { mutableStateOf(StoryboardViewMode.WALL) }
    var inspectedShotId by remember(selectedEpisodeId) { mutableStateOf<String?>(null) }
    val wallColumns = 3
    val wallRows = remember(filteredShots) { filteredShots.chunked(wallColumns) }

    LaunchedEffect(highlightedShotId) {
        val activeId = highlightedShotId ?: return@LaunchedEffect
        delay(2500L)
        if (highlightedShotId == activeId) {
            highlightedShotId = null
        }
    }

    var bookFilter by remember(project.id) { mutableStateOf<String?>(null) }
    var bookTarget by remember(project.id) { mutableStateOf<String?>(null) }
    bookFilter?.let { filter ->
        BookShotDialog(episodes, projectShots, modelActions, filter == "BOOK_AGNES", onDismiss = { bookFilter = null }) {
            bookFilter = null
            bookTarget = it.id
            onSelectEpisode(it.episodeId)
        }
    }
    LaunchedEffect(highlightShotId, bookTarget, shots) {
        val targetId = bookTarget ?: highlightShotId ?: return@LaunchedEffect
        if (shots.none { it.id == targetId }) return@LaunchedEffect

        val wasFilteredOut = filteredShots.none { it.id == targetId }
        val effectiveShots = if (wasFilteredOut) {
            shotStatusFilter = "ALL"
            reviewQuickFilter = StoryboardReviewQuickFilter.ALL
            reviewSceneFilterId = null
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
            if (shots.isNotEmpty()) headerCount += 1 // review filters
            if (scenes.isNotEmpty() && continuityV2?.onSaveSceneSpatialAnchor != null) headerCount += 1
            if (rhythmAuditReport.hasIssues) headerCount += 1

            val offsetInList = 1 + if (viewMode == StoryboardViewMode.WALL) shotPos / wallColumns else shotPos
            if (wasFilteredOut) androidx.compose.runtime.withFrameNanos { }
            listState.scrollToItem(headerCount + offsetInList)
            highlightedShotId = targetId
            if (bookTarget != null) bookTarget = null else onConsumedHighlightShot()
        }
    }

    val renderFullShotCard: @Composable (StoryboardShot) -> Unit = { shot ->
        val fullIndex = shots.indexOfFirst { it.id == shot.id }
        StoryboardShotCard(
            projectImageOverride = projectImageOverride,
            projectModelOverride = projectModelOverride,
            shot = shot,
            shots = shots,
            fullIndex = fullIndex,
            selectedEpisodeId = selectedEpisodeId,
            busyShotActions = busyShotActions,
            lockedShotIds = lockedShotIds,
            episodeReviewNotes = episodeReviewNotes,
            compiledPromptsByShot = compiledPromptsByShot,
            isHighlighted = highlightedShotId == shot.id,
            isReorderingShots = isReorderingShots,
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
            wave8MultiSelectMode = wave8MultiSelectMode,
            wave8Selection = wave8Selection,
            onToggleWave8SelectShot = { id -> wave8Selection = wave8Selection.toggle(id) },
            wave8Busy = wave8Busy || isBatchGenerating || isRestoringSnapshot || isBatchReplacing,
            onWave8BusyChange = { wave8Busy = it },
            wave8Actions = wave8Actions,
            onDeleteShot = onDeleteShot,
            onEditShot = { newShotId = null; editingShot = it },
            onPickLocalImage = { targetShot ->
                pendingLocalImageShot = targetShot
                shotLocalImagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            },
            onGenerateKeyframe = onGenerateKeyframe,
            onReorderShot = onReorderShot,
            onToggleShotLocked = onToggleShotLocked,
            onDuplicateShot = onDuplicateShot,
            onAddReviewNote = onAddReviewNote,
            onToggleReviewNoteResolved = onToggleReviewNoteResolved,
            onDeleteReviewNote = onDeleteReviewNote,
            onPreviewShot = onPreviewShot,
            onCopyCompiledPrompt = { text, msg ->
                clipboardManager.setText(text)
                onStatusMessage(msg)
            },
            onStatusMessage = onStatusMessage,
            scope = scope,
            resolvedContinuity = episodeContinuityV2?.resolvedByShotIndex?.get(shot.shotIndex),
            onApplyContinuityOverride = continuityV2?.let { actions ->
                { override ->
                    scope.launch {
                        actions.onApplyOverride(override).fold(
                            onSuccess = {
                                continuityV2Revision++
                                onStatusMessage("已更新镜 #${override.shotIndex} 连续性覆盖")
                            },
                            onFailure = { err ->
                                onStatusMessage(err.message ?: "更新连续性覆盖失败")
                            }
                        )
                    }
                }
            },
            onRemoveContinuityOverride = continuityV2?.let { actions ->
                { overrideId ->
                    scope.launch {
                        actions.onRemoveOverride(project.id, overrideId).fold(
                            onSuccess = {
                                continuityV2Revision++
                                onStatusMessage("已移除镜 #${shot.shotIndex} 的连续性锁定")
                            },
                            onFailure = { err ->
                                onStatusMessage(err.message ?: "移除连续性锁定失败")
                            }
                        )
                    }
                }
            }
        )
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
                    chapterLocked = chapterLocked,
                    chapterLockEnabled = chapterLockEnabled,
                    onChapterLockClick = { if (chapterLocked) confirmUnlock = true else setChapterLocked(true) },
                    shotStatusFilter = shotStatusFilter,
                    onShotStatusFilterChange = {
                        if (it.startsWith("BOOK_")) bookFilter = it else shotStatusFilter = it
                    },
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
                        shots = shots.filter { it.episodeId == currentEp.id }.sortedBy { it.shotIndex },
                        characters = characters,
                        onAppend = if (creatingShot || onCreateShot == null) null else { passage ->
                            val draft = StoryboardShot(
                                id = "shot_${java.util.UUID.randomUUID()}", episodeId = currentEp.id,
                                projectId = project.id, shotIndex = (shots.maxOfOrNull { it.shotIndex } ?: 0) + 1,
                                dialogue = passage.dialogue, narration = passage.narration,
                                visualPrompt = passage.narration.trim().take(120).ifBlank { "说话者神情特写" },
                                providerId = project.defaultProviderId
                            )
                            editingShot = draft
                            newShotId = draft.id
                        },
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
                        isInsertingShot = creatingShot,
                        onRetryFailed = onRetryFailed,
                        onRetryFailedWithFallback = onRetryFailedWithFallback,
                        chapterSettingsEnabled = chapterSettingsEnabled,
                        onEditChapterTextPrompt = if (setChapterPrompt == null) null else ({ chapterPromptDialogMode = ShotImageMode.TEXT_TO_IMAGE }),
                        onEditChapterPrompt = if (setChapterPrompt == null) null else ({ chapterPromptDialogMode = ShotImageMode.IMAGE_TO_IMAGE }),
                        onSelectChapterModel = if (modelActions == null) null else ({ showChapterModels = true }),
                        onSetChapterImageMode = if (selectChapterMode == null) null else ::setChapterImageMode,
                        onSelectChapterLighting = if (selectChapterLighting == null) null else ::setChapterLightingPreset,
                        productionCostEstimate = productionCostEstimate,
                        isEstimatingCost = isEstimatingCost,
                        onEstimateEpisodeCost = onEstimateEpisodeCost,
                        onOpenQueue = onOpenQueue,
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
                        lockedShotIds = lockedShotIds,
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
                        continuityStates = continuityStates,
                        continuityWarningsCount = continuityWarningsCount,
                        continuityWarningSummary = continuityWarningSummary,
                        isExtractingContinuity = isExtractingContinuity,
                        onAddContinuityState = onAddContinuityState,
                        onAddContinuityStateWithEndEpisode = onAddContinuityStateWithEndEpisode,
                        onToggleContinuityStateActive = onToggleContinuityStateActive,
                        previousEpisodeEndStates = episodeContinuityV2?.previousEpisodeEndStates.orEmpty(),
                        onApplyOpeningChoice = continuityV2?.takeIf { currentEp != null }?.let { actions ->
                            { choice: ChapterOpeningContinuityChoice ->
                                scope.launch {
                                    actions.onApplyOpeningChoice(project.id, selectedEpisodeId, choice).fold(
                                        onSuccess = { msg ->
                                            continuityV2Revision++
                                            onStatusMessage(msg)
                                        },
                                        onFailure = { err ->
                                            onStatusMessage(err.message ?: "应用章首承接策略失败")
                                        }
                                    )
                                }
                            }
                        },
                        onSolidifyArcBaseline = continuityV2?.takeIf { currentEp != null && episodeContinuityV2?.hasV2Snapshot == true }?.let { actions ->
                            { label: String ->
                                scope.launch {
                                    actions.onSolidifyBaseline(project.id, selectedEpisodeId, label).fold(
                                        onSuccess = { cp ->
                                            continuityV2Revision++
                                            onStatusMessage("已固化基线「${cp.label}」，自第 ${cp.effectiveFromEpisode} 话起生效")
                                        },
                                        onFailure = { err ->
                                            onStatusMessage(err.message ?: "固化阶段基线失败")
                                        }
                                    )
                                }
                            }
                        },
                        foreshadowings = foreshadowings,
                        onSaveForeshadowing = continuityV2?.onSaveForeshadowing?.let { saver ->
                            { entry: ForeshadowingEntry ->
                                scope.launch {
                                    saver(project.id, entry).fold(
                                        onSuccess = { updated ->
                                            foreshadowings = updated
                                            onStatusMessage("已保存伏笔：${entry.visualCue}")
                                        },
                                        onFailure = { err ->
                                            onStatusMessage(err.message ?: "保存伏笔失败")
                                        }
                                    )
                                }
                            }
                        },
                        onOpenDialogueProofread = continuityV2?.onProofreadDialogue?.takeIf { currentEp != null }?.let { check ->
                            {
                                scope.launch {
                                    check(project.id, selectedEpisodeId).fold(
                                        onSuccess = { lines -> proofreadLines = lines },
                                        onFailure = { err -> onStatusMessage(err.message ?: "纯台词校对失败") }
                                    )
                                }
                            }
                        },
                        onDeleteContinuityState = onDeleteContinuityState,
                        onAutoExtractContinuity = onAutoExtractContinuity,
                        onCompactContinuity = onCompactContinuity,
                        onClearAutoContinuity = onClearAutoContinuity,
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

            if (shots.isNotEmpty()) {
                item(key = "storyboard_review_filter_bar_${selectedEpisodeId}") {
                    StoryboardReviewFilterBar(
                        shots = shots,
                        scenes = scenes,
                        directions = chapterDirections,
                        profiles = reviewProfiles,
                        activeQuickFilter = reviewQuickFilter,
                        onSelectQuickFilter = { reviewQuickFilter = it },
                        activeSceneFilterId = reviewSceneFilterId,
                        onSelectSceneFilterId = { reviewSceneFilterId = it },
                        canBatchDirector = wave8Actions.onBatchApplySceneDirection != null && chapterSettingsEnabled,
                        selectedCount = wave8Selection.selectionCount,
                        onOpenBatchDirector = { showBatchSceneDirectorDialog = true }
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

            if (filteredShots.isNotEmpty()) {
                if (scenes.isNotEmpty() && continuityV2?.onSaveSceneSpatialAnchor != null) {
                    item(key = "scene_spatial_anchor_bar_${selectedEpisodeId}") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ChipButton(
                                label = "场景陈设锚点",
                                selected = false,
                                enabled = !wave8Busy
                            ) { showSceneAnchorDialog = true }
                        }
                    }
                }
                if (rhythmAuditReport.hasIssues) {
                    item(key = "webtoon_rhythm_audit_${selectedEpisodeId}") {
                        val hasSilentIssue = rhythmAuditReport.issues.any {
                            it.kind == WebtoonRhythmIssueKind.MISSING_SILENT_BREATHING ||
                                it.kind == WebtoonRhythmIssueKind.DIALOGUE_PACKED_STREAK
                        }
                        WebtoonRhythmAuditCard(
                            report = rhythmAuditReport,
                            expanded = rhythmAuditExpanded,
                            onToggleExpanded = { rhythmAuditExpanded = !rhythmAuditExpanded },
                            canAutoOptimize = autoOptimizeRhythm != null && chapterSettingsEnabled && !wave8Busy,
                            onAutoOptimize = ::runAutoOptimizeRhythm,
                            canTrimSilent = hasSilentIssue && applySilentTrim != null && silentCandidates.isNotEmpty() && chapterSettingsEnabled && !wave8Busy,
                            silentCandidateCount = silentCandidates.size,
                            onTrimSilent = ::runSilentBreathingTrim,
                            onJumpToShot = { targetShotId ->
                                highlightedShotId = targetShotId
                                inspectedShotId = targetShotId
                            }
                        )
                    }
                }
                item(key = "storyboard_view_mode_bar_${selectedEpisodeId}") {
                    StoryboardViewModeBar(
                        totalCount = filteredShots.size,
                        completedCount = filteredShots.count { it.status == ShotStatus.COMPLETED },
                        failedCount = filteredShots.count { it.status == ShotStatus.FAILED },
                        viewMode = viewMode,
                        onSelectViewMode = { viewMode = it }
                    )
                }

                when (viewMode) {
                    StoryboardViewMode.WALL -> {
                        itemsIndexed(wallRows, key = { _, row -> "wall_${row.first().id}" }) { _, rowShots ->
                            StoryboardWallRow(
                                rowShots = rowShots,
                                columns = wallColumns,
                                lockedShotIds = lockedShotIds,
                                unresolvedReviewShotIds = unresolvedReviewShotIds,
                                highlightedShotId = highlightedShotId,
                                multiSelectMode = wave8MultiSelectMode,
                                selection = wave8Selection,
                                onClickShot = { clicked ->
                                    if (wave8MultiSelectMode) {
                                        wave8Selection = wave8Selection.toggle(clicked.id)
                                    } else {
                                        inspectedShotId = clicked.id
                                    }
                                }
                            )
                        }
                    }
                    StoryboardViewMode.WEBTOON_PREVIEW -> {
                        itemsIndexed(filteredShots, key = { _, it -> "webtoon_${it.id}" }) { _, shot ->
                            StoryboardWebtoonPreviewPanel(
                                shot = shot,
                                chapterRevision = modelActions?.chapterRevision ?: 0,
                                loadSummary = modelActions?.loadSummary,
                                isHighlighted = highlightedShotId == shot.id,
                                onClick = {
                                    if (wave8MultiSelectMode) {
                                        wave8Selection = wave8Selection.toggle(shot.id)
                                    } else {
                                        inspectedShotId = shot.id
                                    }
                                },
                                canQuickEdit = !wave8MultiSelectMode && !wave8Busy && shot.id !in lockedShotIds,
                                onQuickUpdatePreview = wave8Actions.onQuickUpdateWebtoonPreview?.let { updater ->
                                    { newRhythm, newPlacement ->
                                        scope.launch {
                                            updater(shot, newRhythm, newPlacement).fold(
                                                onSuccess = { msg ->
                                                    modelActions?.loadChapterDirections?.invoke(selectedEpisodeId)
                                                        ?.onSuccess { chapterDirections = it }
                                                    onStatusMessage(msg)
                                                },
                                                onFailure = { err -> onStatusMessage(err.message ?: "更新预演设置失败") }
                                            )
                                        }
                                    }
                                },
                                onQuickSwitchCandidate = wave8Actions.onRestoreKeyframeVersion?.let { restorer ->
                                    switchHandler@{ path ->
                                        if (wave8Busy) return@switchHandler
                                        wave8Busy = true
                                        scope.launch {
                                            try {
                                                restorer(shot.id, path).fold(
                                                    onSuccess = { onStatusMessage("镜 #${shot.shotIndex} 已切换候选图") },
                                                    onFailure = { err -> onStatusMessage(err.message ?: "切换候选图失败") }
                                                )
                                            } finally {
                                                wave8Busy = false
                                            }
                                        }
                                    }
                                },
                                onQuickRefineFace = wave8Actions.onRefineShotFace?.let { refiner ->
                                    refineHandler@{
                                        if (wave8Busy) return@refineHandler
                                        wave8Busy = true
                                        scope.launch {
                                            try {
                                                refiner(shot.id).fold(
                                                    onSuccess = { onStatusMessage("镜 #${shot.shotIndex} 一键修脸完成") },
                                                    onFailure = { err -> onStatusMessage(err.message ?: "修脸失败") }
                                                )
                                            } finally {
                                                wave8Busy = false
                                            }
                                        }
                                    }
                                },
                                onQuickRegenerate = { onGenerateKeyframe(shot.id) },
                                onQuickInsertEmotionAfter = wave8Actions.onInsertEmotionBeatAfter?.let { inserter ->
                                    insertHandler@{
                                        if (wave8Busy) return@insertHandler
                                        wave8Busy = true
                                        scope.launch {
                                            try {
                                                inserter(shot.id).fold(
                                                    onSuccess = { added -> onStatusMessage("已在镜 #${shot.shotIndex} 后插入情绪留白特写（镜 #${added.shotIndex}）") },
                                                    onFailure = { err -> onStatusMessage(err.message ?: "插入情绪特写格失败") }
                                                )
                                            } finally {
                                                wave8Busy = false
                                            }
                                        }
                                    }
                                }
                            )
                        }
                    }
                    StoryboardViewMode.COMPACT -> {
                        itemsIndexed(filteredShots, key = { _, it -> "compact_${it.id}" }) { _, shot ->
                            StoryboardCompactShotRow(
                                shot = shot,
                                isLocked = shot.id in lockedShotIds,
                                hasUnresolvedReview = shot.id in unresolvedReviewShotIds,
                                isHighlighted = highlightedShotId == shot.id,
                                multiSelectMode = wave8MultiSelectMode,
                                isSelected = wave8Selection.isSelected(shot.id),
                                onClick = {
                                    if (wave8MultiSelectMode) {
                                        wave8Selection = wave8Selection.toggle(shot.id)
                                    } else {
                                        inspectedShotId = shot.id
                                    }
                                }
                            )
                        }
                    }
                    StoryboardViewMode.FULL -> {
                        itemsIndexed(filteredShots, key = { _, it -> it.id }) { _, shot ->
                            renderFullShotCard(shot)
                        }
                    }
                }
            }
        }

        val inspectedIndex = inspectedShotId?.let { targetId ->
            filteredShots.indexOfFirst { it.id == targetId }
        } ?: -1
        val inspectedShot = filteredShots.getOrNull(inspectedIndex)
        if (inspectedShot != null) {
            StoryboardShotInspectorSheet(
                shot = inspectedShot,
                currentPosition = inspectedIndex,
                totalCount = filteredShots.size,
                canGoPrev = inspectedIndex > 0,
                canGoNext = inspectedIndex in 0 until filteredShots.lastIndex,
                onPrev = {
                    filteredShots.getOrNull(inspectedIndex - 1)?.let { inspectedShotId = it.id }
                },
                onNext = {
                    filteredShots.getOrNull(inspectedIndex + 1)?.let { inspectedShotId = it.id }
                },
                onDismiss = { inspectedShotId = null }
            ) {
                androidx.compose.runtime.key(inspectedShot.id) {
                    renderFullShotCard(inspectedShot)
                }
            }
        }

        editingShot?.let { target ->
            EditShotDialog(
                shot = target,
                errorMessage = dialogError,
                saving = creatingShot,
                characters = characters,
                scenes = scenes,
                onUploadLocalImage = onUploadLocalImage,
                onDismiss = { if (!creatingShot) { editingShot = null; dialogError = null } },
                onSave = { updated ->
                    if (newShotId != target.id && onSaveEditedShot != null) {
                        if (!creatingShot) {
                            creatingShot = true
                            dialogError = null
                            scope.launch {
                                try {
                                    onSaveEditedShot(target, updated).fold(
                                        onSuccess = { editingShot = null },
                                        onFailure = { dialogError = "保存失败：${it.message}" }
                                    )
                                } finally {
                                    creatingShot = false
                                }
                            }
                        }
                    } else if (newShotId != target.id || onCreateShot == null) {
                        dialogError = null
                        onSaveShot(updated)
                        editingShot = null
                    } else if (!creatingShot) {
                        creatingShot = true
                        dialogError = null
                        scope.launch {
                            try {
                                onCreateShot(updated).fold(
                                    onSuccess = {
                                        editingShot = null
                                        onStatusMessage("已新增分镜 #${it.shotIndex}")
                                    },
                                    onFailure = { dialogError = "新增失败：${it.message}" }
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
@Composable
private fun WebtoonRhythmAuditCard(
    report: WebtoonRhythmAuditReport,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    canAutoOptimize: Boolean,
    onAutoOptimize: () -> Unit,
    canTrimSilent: Boolean = false,
    silentCandidateCount: Int = 0,
    onTrimSilent: () -> Unit = {},
    onJumpToShot: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.FlameOrange.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onToggleExpanded),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "条漫视觉节奏体检 · ${report.issues.size} 处待破局（静音 ${report.silentShotCount}/${report.totalShots}）",
                    color = HuangguoColors.FlameOrange,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (expanded) "点击单条预警可直接打开该镜精修抽屉" else "${report.issues.first().summary}（点此展开详情）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
            if (canTrimSilent) {
                ChipButton(
                    label = "静默精简($silentCandidateCount)",
                    selected = false,
                    onClick = onTrimSilent
                )
            }
            if (canAutoOptimize) {
                ChipButton(
                    label = "一键破局优化",
                    selected = true,
                    onClick = onAutoOptimize
                )
            }
            ChipButton(
                label = if (expanded) "收起" else "展开",
                selected = false,
                onClick = onToggleExpanded
            )
        }
        if (expanded) {
            report.issues.take(5).forEach { issue ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangguoColors.InsetSurface)
                        .clickable { onJumpToShot(issue.firstShotId) }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = issue.summary,
                        color = HuangguoColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = issue.suggestion,
                        color = HuangguoColors.TextMuted,
                        fontSize = 10.5.sp
                    )
                }
            }
        }
    }
}
