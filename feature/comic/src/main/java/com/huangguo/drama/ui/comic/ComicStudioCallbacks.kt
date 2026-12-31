package com.huangguo.drama.ui.comic

import com.huangguo.drama.agent.ComicStyleExtractionDraft
import com.huangguo.drama.comic.ComicBatchDeleteResult
import com.huangguo.drama.comic.ComicBatchRestoreResult
import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicBookProductionPlan
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicBookRetryPlan
import com.huangguo.drama.comic.ComicBookRetryReport
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterEndSnapshot
import com.huangguo.drama.data.ComicShotReport
import com.huangguo.drama.data.SyncRequest
import kotlinx.coroutines.flow.Flow
import com.huangguo.drama.comic.ComicFidelityIssue
import com.huangguo.drama.comic.ComicImportConflictPolicy
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicProjectQualityReport
import com.huangguo.drama.comic.ComicPublicationSelection
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicTrashBatchInfo
import com.huangguo.drama.comic.buildComicBookRetryPlan
import com.huangguo.drama.comic.isProductionReady
import java.io.File

/** 作品架异步加载载荷：章节、制片计划、质检报告与可恢复删除批次。 */
internal data class ComicWorksHubData(
    val chapters: List<ComicChapter>,
    val productionPlan: ComicBookProductionPlan?,
    val qualityReport: ComicProjectQualityReport?,
    val trashBatches: List<ComicTrashBatchInfo> = emptyList(),
    val requireVision: Boolean = false,
    val retryPlan: ComicBookRetryPlan = buildComicBookRetryPlan(chapters, requireVision),
    val readyCounts: Map<String, Int> = chapters.associate { chapter ->
        chapter.id to chapter.panels.count { it.isProductionReady(chapter.enableQualityGate, requireVision) }
    }
)

data class ComicCreationModels(
    val primary: String,
    val fallback: String,
    val safetyTier: String,
    val costPerPanelCny: Double
)

data class ComicPublicationExportState(
    val running: Boolean = false,
    val message: String = "",
    val error: String? = null,
    val files: List<String> = emptyList()
)

/**
 * 集中承载小说转漫画三阶段工作台的全部回调与数据载荷，
 * 使 [ComicReaderScreen]、[AgentDirectorScreen] 与 [AgentDirectorRouteHost] 之间保持清晰解耦且完全向后兼容。
 */
data class ComicStudioCallbacks(
    val onImportEditableBundle: (() -> Unit)? = null,
    val onBackupEditableBundle: (() -> Unit)? = null,
    val onImportEditableBundleWithPolicy: ((ComicImportConflictPolicy, (Result<Int>) -> Unit) -> Unit)? = null,
    val estimatedCostPerPanelCny: Double = 0.15,
    val chapterTextProvider: (chapterNumber: Int) -> String = { "" },
    val onRevisePanelSource: (ComicChapter, String, String) -> Unit = { _, _, _ -> },
    val canUndo: (chapterId: String) -> Boolean = { false },
    val canRedo: (chapterId: String) -> Boolean = { false },
    val loadSnapshots: (chapterId: String) -> List<ComicBookStore.ComicSnapshotEntry> = { emptyList() },
    val loadProjectShots: suspend () -> List<com.huangguo.drama.domain.model.StoryboardShot> = { emptyList() },
    val observeShots: ((ComicChapter) -> Flow<ComicShotReport>)? = null,
    val syncShot: suspend (ComicChapter, ComicShotReport, SyncRequest) -> Unit = { _, _, _ -> error("分镜同步不可用") },
    val onSaveRepairNote: suspend (ComicChapter, String, String?) -> Unit = { _, _, _ -> error("待修清单暂不可用") },
    val onPlaceBubbles: (ComicChapter) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onRestoreSnapshot: (snapshotId: String) -> Unit = {},
    val onConfirmReplacement: (ComicChapter, String) -> Unit = { _, _ -> },
    val onRenderSelectedPanels: (panelIds: Set<String>) -> Unit = {},
    val onSplitPanel: (panelId: String) -> Unit = {},
    val onMergeAdjacentPanels: (firstPanelId: String, secondPanelId: String) -> Unit = { _, _ -> },
    val onFixFidelityIssue: (issue: ComicFidelityIssue) -> Unit = {},
    val onRecheckFidelity: () -> Unit = {},
    val loadComicBible: suspend () -> ComicBibleState? = { null },
    val onSaveComicBible: suspend (ComicBibleState) -> ComicBibleState = { error("视觉设定暂不可用") },
    val onPickAssetImage: ((onPickedPath: (String) -> Unit) -> Unit)? = null,
    val onSubmitRegionInpaint: (panelId: String, maskPngFile: File, instruction: String, regionSummary: String) -> Unit = { _, _, _, _ -> },
    val onGeneratePanelCandidates: (panelId: String, count: Int) -> Unit = { _, _ -> },
    val onSelectPanelCandidate: (panelId: String, candidateId: String) -> Unit = { _, _ -> },
    val onUpdateChapterAspect: (aspect: ComicPanelAspect, panelId: String?) -> Unit = { _, _ -> },
    val onUpdatePageAdvancedLayout: (
        pageIndex: Int,
        template: ComicPageLayoutTemplate,
        isDoubleSpread: Boolean,
        borderless: Boolean,
        bleedOut: Boolean,
        customPanelWeights: List<Float>,
        gutterScale: Float,
        marginScale: Float
    ) -> Unit = { _, _, _, _, _, _, _, _ -> },
    val onApplyBubbleStyleToChapter: (ComicSpeechBubble) -> Unit = {},
    val loadAllProjectChapters: suspend () -> List<ComicChapter> = { emptyList() },
    val loadBookProductionPlan: suspend (List<ComicChapter>) -> ComicBookProductionPlan? = { null },
    val loadProjectQualityReport: (List<ComicChapter>) -> ComicProjectQualityReport? = { null },
    val onDeleteChaptersRecoverably: (
        chapterIds: List<String>,
        expectedChapters: Map<String, ComicChapter>
    ) -> Unit = { _, _ -> },
    val loadRecoverableDeleteBatches: suspend () -> List<ComicTrashBatchInfo> = { emptyList() },
    val onRestoreDeletedChapters: (batchId: String) -> Unit = {},
    val batchDeleteResult: ComicBatchDeleteResult? = null,
    val onClearBatchDeleteResult: () -> Unit = {},
    val batchRestoreResult: ComicBatchRestoreResult? = null,
    val onClearBatchRestoreResult: () -> Unit = {},
    val onSetPrimaryEdition: (chapterId: String, expectedChapter: ComicChapter) -> Unit = { _, _ -> },
    val onUpdateEditionLabel: (chapterId: String, editionLabel: String, expectedChapter: ComicChapter) -> Unit =
        { _, _, _ -> },
    val onNormalizePrimaryEditions: () -> Unit = {},
    val onStartPlannedBatch: (List<Int>, Boolean, ComicBookProductionPlan) -> Unit = { _, _, _ -> },
    val onRetryAllBookFailedPanels: (ComicBookRetryPlan) -> Unit = {},
    val onBranchEdition: (ComicChapter) -> Unit = {},
    val estimateBookRetryCostCny: suspend (ComicBookRetryPlan) -> Double? = { null },
    val bookRetryReport: ComicBookRetryReport? = null,
    val onClearBookRetryReport: () -> Unit = {},
    val requireVisionForPublication: () -> Boolean = { false },
    val publicationExportState: ComicPublicationExportState = ComicPublicationExportState(),
    val onCancelPublicationExport: () -> Unit = {},
    val onOpenPublicationExport: (String) -> Unit = {},
    val onSharePublicationExport: (String) -> Unit = {},
    val onExportPublishBundle: (selection: ComicPublicationSelection, action: ComicPublishBundleAction, config: ComicBookPublishConfig) -> Unit = { _, _, _ -> },
    val onUpdateContinuity: (expected: ComicChapter, notes: String) -> Unit = { _, _ -> },
    val onUpdateEndSnapshot: (
        expected: ComicChapter,
        notes: String,
        snapshot: ComicChapterEndSnapshot?,
        snapshotChanged: Boolean
    ) -> Unit = { _, _, _, _ -> },
    val onExtractComicStyle: (suspend (List<String>) -> String)? = null,
    val onExtractComicStyleProfile: (suspend (List<String>) -> ComicStyleExtractionDraft)? = null,
    val onCleanupOldPanelRevisions: (chapterId: String, keepLatestCount: Int) -> Unit = { _, _ -> },
    val loadCreationModels: (suspend () -> ComicCreationModels)? = null
)
