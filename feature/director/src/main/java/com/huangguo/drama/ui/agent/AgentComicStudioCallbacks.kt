package com.huangguo.drama.ui.agent

import com.huangguo.drama.comic.ComicBookPlanner
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.ui.comic.ComicStudioCallbacks
import com.huangguo.drama.ui.comic.ComicCreationModels
import com.huangguo.drama.comic.ComicBibleStore
import com.huangguo.drama.data.estimateImageCallCostCny
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.runCatchingCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.huangguo.drama.data.observeComicShots
import kotlinx.coroutines.flow.first
import com.huangguo.drama.data.syncComicShot

/** 将漫画三阶段工作台的回调装配到当前会话的运行时方法上。 */
private fun ImageModelConfig.creationLabel(): String =
    modelName.ifBlank { providerType.displayName } + if (isReadyForRemote()) "" else "（配置不可用）"

private suspend fun AgentComicRuntime.creationModels(): ComicCreationModels = withContext(Dispatchers.IO) {
    val primary = comicImageConfig()
    val fallback = runCatchingCancellable { repository.resolveFallbackImageConfig(primary) }.getOrNull()
    val tier = runCatchingCancellable {
        val store = checkNotNull(comicBookStore)
        ComicBibleStore(store.rootFilesDir).loadBible(pid)?.cloudSafetyTier?.label ?: "关闭"
    }.getOrDefault("读取失败")
    ComicCreationModels(
        primary = primary.creationLabel(),
        fallback = when {
            fallback == null -> "未配置或不可用"
            primary.sameBillingRoute(fallback) -> "与主模型相同，无独立兜底"
            else -> fallback.creationLabel()
        },
        safetyTier = tier,
        costPerPanelCny = if (primary.isReadyForRemote()) repository.estimateImageCallCostCny(primary) else 0.0
    )
}

internal fun AgentComicRuntime.buildComicStudioCallbacks(): ComicStudioCallbacks = ComicStudioCallbacks(
    loadCreationModels = { creationModels() },
    onImportEditableBundle = if (comicBookStore == null || tasks[pid] != null) null else ({
        startBundleImport(ComicImportConflictPolicy.SAVE_AS_NEW_VERSION, null)
    }),
    onBackupEditableBundle = if (comicBookStore == null || tasks[pid] != null) null else ({
        backupComicProject(activeProject?.title.orEmpty())
    }),
    onImportEditableBundleWithPolicy = if (comicBookStore == null) null else ({ policy, onResult ->
        startBundleImport(policy, onResult)
    }),
    estimatedCostPerPanelCny = comicImagePrice,
    chapterTextProvider = { chapterNum ->
        episodes.singleOrNull { it.projectId == pid && it.episodeNumber == chapterNum }
            ?.let(ComicBookPlanner::sourceText)
            .orEmpty()
    },
    onRevisePanelSource = { expected, panelId, source -> revisePanelSource(expected, panelId, source) },
    canUndo = { cid -> comicBookStore?.canUndo(pid, cid) == true },
    canRedo = { cid -> comicBookStore?.canRedo(pid, cid) == true },
    loadSnapshots = { cid -> comicBookStore?.listSnapshots(pid, cid).orEmpty() },
    loadProjectShots = { repository.observeProjectShots(pid).first() },
    observeShots = repository::observeComicShots,
    syncShot = { expected, report, request ->
        fun current() = isCurrent() && pid == expected.projectId && !isComicBusy &&
            activeComicChapter?.let { it.id == expected.id && it.createdAtMs == expected.createdAtMs } == true
        check(current()) { "作品已切换或正在执行任务" }
        repository.syncComicShot(expected, report, request)
        if (current()) reloadComicChapters(expected.id)
    },
    onSaveRepairNote = { chapter, id, note -> saveRepairNote(chapter, id, note) },
    onPlaceBubbles = { placeChapterBubbles(it) },
    onUndo = { undoComic() },
    onRedo = { redoComic() },
    onRestoreSnapshot = { snapId -> restoreSnapshot(snapId) },
    onConfirmReplacement = { expected, panelId -> confirmPanelReplacement(expected, panelId) },
    onRenderSelectedPanels = { selectedIds -> renderSelectedPanels(selectedIds) },
    onSplitPanel = { panelId -> splitPanel(panelId) },
    onMergeAdjacentPanels = { firstId, secondId -> mergeAdjacentPanels(firstId, secondId) },
    onFixFidelityIssue = { issue -> fixFidelityIssue(issue) },
    onRecheckFidelity = { recheckFidelity() },
    loadComicBible = { loadComicBible() },
    onSaveComicBible = { state -> saveComicBible(state) },
    onExtractComicStyle = { images -> extractStyleDraft(images) },
    onExtractComicStyleProfile = { images -> extractStyleProfileDraft(images) },
    onPickAssetImage = { callback -> pickAssetImage(callback) },
    onSubmitRegionInpaint = { panelId, maskPng, instruction, regionSummary ->
        submitRegionInpaint(panelId, maskPng, instruction, regionSummary)
    },
    onGeneratePanelCandidates = { panelId, count -> generatePanelCandidates(panelId, count) },
    onSelectPanelCandidate = { panelId, candidateId -> selectPanelCandidate(panelId, candidateId) },
    onUpdateChapterAspect = { aspect, panelId -> updateChapterAspect(aspect, panelId) },
    onUpdatePageAdvancedLayout = { pageIdx, tpl, doubleSpread, borderless, bleedOut, weights, gutterScale, marginScale ->
        updatePageAdvancedLayout(
            pageIdx, tpl, doubleSpread, borderless, bleedOut, weights, gutterScale, marginScale
        )
    },
    onApplyBubbleStyleToChapter = { bubble -> applyBubbleStyleToChapter(bubble) },
    loadAllProjectChapters = { loadAllProjectChapters() },
    loadBookProductionPlan = { chs -> loadBookProductionPlan(chs) },
    loadProjectQualityReport = { chs -> loadProjectQualityReport(chs) },
    onDeleteChaptersRecoverably = { targetIds, expectedChapters ->
        deleteChaptersRecoverably(targetIds, expectedChapters)
    },
    loadRecoverableDeleteBatches = { loadRecoverableDeleteBatches() },
    onRestoreDeletedChapters = { batchId -> restoreDeletedChapters(batchId) },
    batchDeleteResult = comicBatchDeleteResult,
    onClearBatchDeleteResult = { comicBatchDeleteResult = null },
    batchRestoreResult = comicBatchRestoreResult,
    onClearBatchRestoreResult = { comicBatchRestoreResult = null },
    onSetPrimaryEdition = { chapterId, expectedChapter -> setPrimaryEdition(chapterId, expectedChapter) },
    onUpdateEditionLabel = { chapterId, editionLabel, expectedChapter ->
        updateEditionLabel(chapterId, editionLabel, expectedChapter)
    },
    onNormalizePrimaryEditions = { normalizePrimaryEditions() },
    onStartPlannedBatch = { chapterNumbers, runInBg, confirmed ->
        startPlannedBatch(chapterNumbers, runInBg, confirmed)
    },
    onRetryAllBookFailedPanels = { confirmed -> retryAllBookFailedPanels(confirmed) },
    onBranchEdition = { original -> branchEdition(original) },
    estimateBookRetryCostCny = { plan -> estimateBookRetryCostCny(plan) },
    bookRetryReport = comicBookRetryReport,
    onClearBookRetryReport = { comicBookRetryReport = null },
    requireVisionForPublication = { comicRequiresVision },
    publicationExportState = state.publicationExport,
    onCancelPublicationExport = { cancelComicBusy() },
    onOpenPublicationExport = { path -> openPublicationExport(path, share = false) },
    onSharePublicationExport = { path -> openPublicationExport(path, share = true) },
    onExportPublishBundle = { expected, action, config -> exportPublishBundle(expected, action, config) },
    onUpdateContinuity = { expected, notes -> updateContinuity(expected, notes) },
    onUpdateEndSnapshot = { expected, notes, snapshot, snapshotChanged ->
        updateContinuityAndSnapshot(expected, notes, snapshot, snapshotChanged)
    },
    onCleanupOldPanelRevisions = { chapterId, keepLatestCount -> cleanupOldPanelRevisions(chapterId, keepLatestCount) }
)
