package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPublicationSelection
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.isProductionReady
import com.huangguo.drama.runCatchingCancellable
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val ZOOM_THRESHOLD = 1.05f

fun comicPageTarget(index: Int, count: Int, rightToLeft: Boolean, leftButton: Boolean, scale: Float): Int? {
    if (scale > ZOOM_THRESHOLD || index !in 0 until count) return null
    val step = if (leftButton == rightToLeft) 1 else -1
    return (index + step).takeIf { it in 0 until count }
}

/**
 * 「小说生成漫画」暖纸书卷沉浸阅读器：
 * 支持竖屏条漫（WEBTOON_STRIP）与传统页漫（MANGA_PAGE）双视图切换、
 * 沉浸式阅读与双指缩放/双击缩放、横向翻页与 RTL 日漫方向、书签与阅读进度、
 * 多话管理、单格大图灯箱、单格气泡与元数据轻编辑，以及长图 / PDF / CBZ 导出。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicReaderScreen(
    chapter: ComicChapter,
    chapters: List<ComicChapterSummary> = emptyList(),
    isBusy: Boolean = false,
    statusMessage: String = "",
    onBack: () -> Unit,
    onSelectChapter: (String) -> Unit = {},
    onToggleFormat: (ComicFormat) -> Unit = {},
    onSavePanel: suspend (ComicPanel, ComicPanel) -> Result<Unit>,
    onReadingProgress: (String, Int) -> Unit = { _, _ -> },
    onRegeneratePanel: (panelId: String, promptOverride: String?) -> Unit = { _, _ -> },
    onRenderMissingPanels: () -> Unit = {},
    onExportStrips: () -> Unit = {},
    onExportPdf: () -> Unit = {},
    onExportCbz: () -> Unit = {},
    isRightToLeft: Boolean = false,
    bookmarkedPages: Set<Int> = emptySet(),
    initialPanelIndex: Int? = null,
    onToggleBookmark: (pageIndex: Int) -> Unit = {},
    onCreateNewChapter: () -> Unit = {},
    onRenameChapter: (String) -> Unit = {},
    onDeleteChapter: (String) -> Unit = {},
    onShareChapter: () -> Unit = {},
    onCancelBusy: () -> Unit = {},
    onChangePageLayout: (pageIndex: Int, template: ComicPageLayoutTemplate) -> Unit = { _, _ -> },
    onMovePanelUp: (panelId: String) -> Unit = {},
    onMovePanelDown: (panelId: String) -> Unit = {},
    onDeletePanel: (panelId: String) -> Unit = {},
    onReplacePanelImage: ((panelId: String) -> Unit)? = null,
    onSharePanel: (panelId: String) -> Unit = {},
    onPublicationSettings: (ComicChapter, String, Boolean) -> Unit = { _, _, _ -> },
    onInsertPanel: (ComicChapter, ComicPanel, Int) -> Unit = { _, _, _ -> },
    onRestorePanelImage: (ComicChapter, String, String) -> Unit = { _, _, _ -> },
    onExportOmnibus: (List<String>, String, Boolean, Boolean, Boolean) -> Unit = { _, _, _, _, _ -> },
    onToggleReadingDirection: (ComicReadingDirection) -> Unit = {},
    onInspectChapterQuality: (autoHeal: Boolean, panelId: String?) -> Unit = { _, _ -> },
    studioCallbacks: ComicStudioCallbacks = ComicStudioCallbacks(),
    projectTitle: String = "",
    openPublication: Boolean = false,
    openPanelId: String? = null,
    onReaderTargetOpened: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var editingPanelId by remember(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.format) { mutableStateOf<String?>(null) }
    var viewingPanelId by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf<String?>(null) }
    var isImmersive by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf(false) }
    var activePageIndex by remember(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.format) {
        mutableIntStateOf(chapter.lastReadPageIndex)
    }
    fun showPage(index: Int) {
        if (activePageIndex != index) {
            activePageIndex = index
            onReadingProgress(chapter.id, index)
        }
    }
    var publicationChapter by remember(chapter.projectId, chapter.id) { mutableStateOf<ComicChapter?>(null) }
    var insertTarget by remember(chapter.projectId, chapter.id) { mutableStateOf<Pair<ComicChapter, Int>?>(null) }
    var showOmnibus by remember(chapter.projectId, chapter.id) { mutableStateOf(false) }
    var showReaderMenu by remember(chapter.projectId, chapter.id) { mutableStateOf(false) }
    var showRenameDialog by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf(false) }
    var showDeleteChapterConfirm by remember(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.contentVersion) { mutableStateOf(false) }
    var showDraftWorkbench by remember(chapter.projectId, chapter.id, chapter.createdAtMs) { mutableStateOf(false) }
    var pendingDraftChapterId by remember(chapter.projectId) { mutableStateOf<String?>(null) }
    LaunchedEffect(chapter.projectId, chapter.id, pendingDraftChapterId) {
        if (pendingDraftChapterId == chapter.id) {
            pendingDraftChapterId = null
            showDraftWorkbench = true
        }
    }
    var showProof by remember(chapter.projectId, chapter.id, chapter.createdAtMs) { mutableStateOf(false) }
    var showFidelityDialog by remember(chapter.projectId, chapter.id, chapter.createdAtMs) { mutableStateOf(false) }
    var showBibleSheet by remember(chapter.projectId) { mutableStateOf(false) }
    var showWorksHub by remember(chapter.projectId) { mutableStateOf(false) }
    var publicationSelection by remember(chapter.projectId) { mutableStateOf<ComicPublicationSelection?>(null) }
    LaunchedEffect(openPanelId, chapter.id) {
        if (openPanelId != null) {
            editingPanelId = openPanelId
            onReaderTargetOpened()
        }
    }
    LaunchedEffect(openPublication, chapter.projectId) {
        if (openPublication) {
            publicationSelection = ComicPublicationSelection(listOf(chapter))
            onReaderTargetOpened()
        }
    }
    var inpaintTarget by remember(chapter.projectId, chapter.id, chapter.createdAtMs) { mutableStateOf<Pair<String, Int>?>(null) }
    var showSnapshotsDialog by remember(chapter.projectId, chapter.id) { mutableStateOf(false) }
    var historyAttempt by remember(chapter.projectId, chapter.id) { mutableIntStateOf(0) }
    var historyResult by remember(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.updatedAtMs,
        chapter.contentVersion, historyAttempt) {
        mutableStateOf<Result<Pair<List<com.huangguo.drama.comic.ComicBookStore.ComicSnapshotEntry>, Boolean>>?>(null)
    }
    LaunchedEffect(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.updatedAtMs, chapter.contentVersion, historyAttempt) {
        historyResult = runCatchingCancellable {
            withContext(Dispatchers.IO) { studioCallbacks.loadSnapshots(chapter.id) to studioCallbacks.canRedo(chapter.id) }
        }
    }
    val history = historyResult?.getOrNull()
    var showAspectDialog by remember(chapter.projectId, chapter.id) { mutableStateOf(false) }
    var showAdvancedLayoutDialog by remember(chapter.projectId, chapter.id) { mutableStateOf(false) }

    val requireVision = studioCallbacks.requireVisionForPublication()
    var measuredReady by remember(chapter.projectId, chapter.id, chapter.contentVersion, requireVision) { mutableStateOf<Int?>(null) }
    LaunchedEffect(chapter.projectId, chapter.id, chapter.panels, chapter.contentVersion, chapter.enableQualityGate, requireVision) {
        measuredReady = withContext(Dispatchers.IO) {
            chapter.panels.count { it.isProductionReady(chapter.enableQualityGate, requireVision) }
        }
    }
    val readyCount = measuredReady?.coerceAtMost(chapter.panels.size)
    val missingCount = chapter.panels.size - (readyCount ?: chapter.panels.size)
    val orderedPanels = remember(chapter.panels) { chapter.panels.sortedBy { it.panelIndex } }
    val editingPanelIndex = editingPanelId?.let { targetId -> orderedPanels.indexOfFirst { it.id == targetId } } ?: -1
    val editingPanel = orderedPanels.getOrNull(editingPanelIndex)
    val viewingPanel = remember(chapter.panels, viewingPanelId) {
        viewingPanelId?.let { targetId -> chapter.panels.firstOrNull { it.id == targetId } }
    }
    val isCurrentPageBookmarked = activePageIndex in bookmarkedPages

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
            ComicReaderTopBar(
                chapter = chapter,
                chapters = chapters,
                isBusy = isBusy,
                statusMessage = statusMessage,
                onBack = onBack,
                onSelectChapter = onSelectChapter,
                onToggleFormat = onToggleFormat,
                onToggleBookmark = onToggleBookmark,
                onCancelBusy = onCancelBusy,
                isImmersive = isImmersive,
                readyCount = readyCount,
                isCurrentPageBookmarked = isCurrentPageBookmarked,
                activePageIndex = activePageIndex,
                onOpenStoryboard = { showDraftWorkbench = true },
                onOpenWorks = { showWorksHub = true },
                onOpenExport = { publicationSelection = ComicPublicationSelection(listOf(chapter)) },
                onOpenMore = { showReaderMenu = true },
                onRenderMissingPanels = onRenderMissingPanels
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val currentChapterIndex = remember(chapters, chapter.id) {
                chapters.indexOfFirst { it.id == chapter.id }
            }
            val prevChapterSummary = remember(chapters, currentChapterIndex) {
                if (currentChapterIndex > 0) chapters[currentChapterIndex - 1] else null
            }
            val nextChapterSummary = remember(chapters, currentChapterIndex) {
                if (currentChapterIndex in 0 until chapters.lastIndex) chapters[currentChapterIndex + 1] else null
            }
            androidx.compose.runtime.key(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.format) {
            when (chapter.format) {
                ComicFormat.WEBTOON_STRIP -> {
                    WebtoonStripReaderView(
                        chapterId = chapter.id,
                        panels = chapter.panels,
                        missingCount = missingCount,
                        isBusy = isBusy,
                        initialPanelIndex = initialPanelIndex,
                        initialPageIndex = chapter.lastReadPageIndex,
                        previousChapter = prevChapterSummary,
                        nextChapter = nextChapterSummary,
                        onSelectChapter = onSelectChapter,
                        onActivePageChanged = ::showPage,
                        onToggleImmersive = { isImmersive = !isImmersive },
                        onPanelPreviewClick = { viewingPanelId = it.id },
                        onPanelEditClick = { editingPanelId = it.id },
                        onReviewPanel = { onInspectChapterQuality(false, it) },
                        onRenderMissingPanels = onRenderMissingPanels,
                        onRegeneratePanel = onRegeneratePanel
                    )
                }

                ComicFormat.MANGA_PAGE -> {
                    MangaPageReaderView(
                        chapterId = chapter.id,
                        pages = chapter.pages,
                        panels = chapter.panels,
                        isBusy = isBusy,
                        isImmersive = isImmersive,
                        isRightToLeft = isRightToLeft,
                        bookmarkedPages = bookmarkedPages,
                        initialPanelIndex = initialPanelIndex,
                        initialPageIndex = chapter.lastReadPageIndex,
                        previousChapter = prevChapterSummary,
                        nextChapter = nextChapterSummary,
                        onSelectChapter = onSelectChapter,
                        onToggleReadingDirection = onToggleReadingDirection,
                        onActivePageChanged = ::showPage,
                        onToggleImmersive = { isImmersive = !isImmersive },
                        onToggleBookmark = onToggleBookmark,
                        onChangePageLayout = onChangePageLayout,
                        onPanelPreviewClick = { viewingPanelId = it.id },
                        onPanelEditClick = { editingPanelId = it.id },
                        onRenderMissingPanels = onRenderMissingPanels
                    )
                }
            }

            }

            // 沉浸阅读模式下的轻触退出胶囊提示
            AnimatedVisibility(
                visible = isImmersive,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.TextPrimary.copy(alpha = 0.62f))
                        .clickable { isImmersive = false }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "退出沉浸",
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }

    if (showReaderMenu) {
        ComicReaderChapterMenu(
            chapter = chapter,
            isBusy = isBusy,
            readyCount = readyCount,
            onRenderMissingPanels = onRenderMissingPanels,
            onExportStrips = onExportStrips,
            onExportPdf = onExportPdf,
            onExportCbz = onExportCbz,
            isRightToLeft = isRightToLeft,
            onCreateNewChapter = onCreateNewChapter,
            onShareChapter = onShareChapter,
            onToggleReadingDirection = onToggleReadingDirection,
            onInspectChapterQuality = onInspectChapterQuality,
            hasChapters = chapters.isNotEmpty(),
            snapshotCount = history?.first?.size,
            historyFailed = historyResult?.isFailure == true,
            onRetryHistory = { historyAttempt++ },
            hasUndo = !history?.first.isNullOrEmpty(),
            hasRedo = history?.second == true,
            onUndo = studioCallbacks.onUndo,
            onRedo = studioCallbacks.onRedo,
            onDismiss = { showReaderMenu = false },
            onOpen = { dialog ->
                showReaderMenu = false
                when (dialog) {
                    ReaderDialog.Cover -> publicationChapter = chapter
                    ReaderDialog.Draft -> showDraftWorkbench = true
                    ReaderDialog.Proof -> showProof = true
                    ReaderDialog.Fidelity -> showFidelityDialog = true
                    ReaderDialog.Works -> showWorksHub = true
                    ReaderDialog.Bible -> showBibleSheet = true
                    ReaderDialog.Publication -> publicationSelection = ComicPublicationSelection(listOf(chapter))
                    ReaderDialog.Snapshots -> showSnapshotsDialog = true
                    ReaderDialog.Aspect -> showAspectDialog = true
                    ReaderDialog.Layout -> showAdvancedLayoutDialog = true
                    ReaderDialog.Insert -> insertTarget = chapter to chapter.panels.size
                    ReaderDialog.Omnibus -> showOmnibus = true
                    ReaderDialog.Rename -> showRenameDialog = true
                    ReaderDialog.Delete -> showDeleteChapterConfirm = true
                }
            }
        )
    }

    // 单格大图灯箱（支持双指缩放、双击缩放，并可一键进入「编辑此格」）
    if (viewingPanel != null) {
        ComicPanelLightboxDialog(
            panel = viewingPanel,
            onDismiss = { viewingPanelId = null },
            onEditPanel = {
                val targetId = viewingPanel.id
                viewingPanelId = null
                editingPanelId = targetId
            },
            onSharePanel = { onSharePanel(viewingPanel.id) }
        )
    }

    // 单格气泡与元数据轻编辑弹窗
    if (editingPanel != null) {
        ComicPanelEditorDialog(
            panel = editingPanel,
            chapterVersion = chapter.contentVersion,
            isBusy = isBusy,
            canMoveUp = editingPanelIndex > 0,
            canMoveDown = editingPanelIndex in 0 until chapter.panels.lastIndex,
            onDismiss = { editingPanelId = null },
            onSave = onSavePanel,
            onReview = { onInspectChapterQuality(false, editingPanel.id) },
            onConfirmReplacement = { studioCallbacks.onConfirmReplacement(chapter, editingPanel.id) },
            onRegenerate = { promptOverride ->
                onRegeneratePanel(editingPanel.id, promptOverride)
                editingPanelId = null
            },
            onSplit = {
                editingPanelId = null
                studioCallbacks.onSplitPanel(editingPanel.id)
            },
            onMergeNext = orderedPanels.getOrNull(editingPanelIndex + 1)?.let { next ->
                {
                    editingPanelId = null
                    studioCallbacks.onMergeAdjacentPanels(editingPanel.id, next.id)
                }
            },
            onInsertAfter = {
                editingPanelId = null
                insertTarget = chapter to (editingPanelIndex + 1)
            },
            onMoveUp = { onMovePanelUp(editingPanel.id) },
            onMoveDown = { onMovePanelDown(editingPanel.id) },
            onDeletePanel = {
                val targetId = editingPanel.id
                editingPanelId = null
                onDeletePanel(targetId)
            },
            onReplacePanelImage = onReplacePanelImage?.let { replace -> { replace(editingPanel.id) } },
            onRestoreImage = { path ->
                onRestorePanelImage(chapter, editingPanel.id, path)
                editingPanelId = null
            },
            onSharePanel = { onSharePanel(editingPanel.id) },
            artStyle = chapter.artStyle,
            verticalTextDefault = isRightToLeft,
            onOpenInpaintOrCandidates = { pId, tab ->
                editingPanelId = null
                inpaintTarget = pId to tab
            },
            onApplyBubbleStyleToChapter = studioCallbacks.onApplyBubbleStyleToChapter
        )
    }

    if (showProof) ComicProofDialog(chapter) { showProof = false }

    if (showDraftWorkbench) {
        val sourceNumber = chapter.parentChapterNumber ?: chapter.chapterNumber
        val novel = studioCallbacks.chapterTextProvider(sourceNumber)
        val subEpisodeIndex = chapter.subEpisodeIndex
        ComicLibraryData(
            novel, sourceNumber, chapter.projectId, chapter.id, chapter.title, chapter.createdAtMs,
            subEpisodeIndex, chapter.subEpisodeTotal,
            onDismiss = { showDraftWorkbench = false },
            load = {
                if (subEpisodeIndex == null) novel else {
                    ComicScriptAdapter.splitChapterIntoEpisodes(sourceNumber, chapter.title, novel)
                        .singleOrNull { it.subEpisodeIndex == subEpisodeIndex && it.subEpisodeTotal == chapter.subEpisodeTotal }
                        ?.text.orEmpty()
                }
            }
        ) { latestSource ->
            ComicStoryboardDraftSheet(
                chapter = chapter,
                latestSource = latestSource,
                onRevisePanelSource = studioCallbacks.onRevisePanelSource,
                estimatedCostPerPanelCny = studioCallbacks.estimatedCostPerPanelCny,
                onDismiss = { showDraftWorkbench = false },
                onSavePanelDraft = onSavePanel,
                onRenderSelectedPanels = { ids ->
                    showDraftWorkbench = false
                    studioCallbacks.onRenderSelectedPanels(ids)
                },
                onTestRenderSinglePanel = { pId ->
                    showDraftWorkbench = false
                    onRegeneratePanel(pId, null)
                },
                onSplitPanel = studioCallbacks.onSplitPanel,
                onMergeWithNextPanel = studioCallbacks.onMergeAdjacentPanels,
                onMovePanelUp = onMovePanelUp,
                onMovePanelDown = onMovePanelDown
            )
        }
    }

    if (showFidelityDialog) {
        ComicFidelityDialog(
            isBusy = isBusy,
            chapter = chapter,
            novelFallbackText = studioCallbacks.chapterTextProvider(chapter.parentChapterNumber ?: chapter.chapterNumber),
            onDismiss = { showFidelityDialog = false },
            onJumpToPanel = { pId ->
                showFidelityDialog = false
                editingPanelId = pId
            },
            onFixIssue = studioCallbacks.onFixFidelityIssue,
            onRecheckFidelity = studioCallbacks.onRecheckFidelity
        )
    }

    if (showBibleSheet) {
        ComicLibraryData(chapter.projectId, onDismiss = { showBibleSheet = false },
            load = { checkNotNull(studioCallbacks.loadComicBible()) { "无法读取角色和场景设定" } }) { bibleState ->
            ComicBibleSheet(
                initialState = bibleState,
                onDismiss = { showBibleSheet = false },
                onSave = studioCallbacks.onSaveComicBible,
                onPickImageForTarget = studioCallbacks.onPickAssetImage
            )
        }
    }

    if (showWorksHub) {
        ComicLibraryData(chapter.projectId, chapters, chapter.contentVersion, requireVision, onDismiss = { showWorksHub = false },
            load = {
                val book = studioCallbacks.loadAllProjectChapters()
                ComicWorksHubData(
                    chapters = book,
                    requireVision = requireVision,
                    productionPlan = studioCallbacks.loadBookProductionPlan(book),
                    qualityReport = studioCallbacks.loadProjectQualityReport(book),
                    trashBatches = studioCallbacks.loadRecoverableDeleteBatches()
                )
            }) { data ->
        ComicWorksHubSheet(
            chapters = data.chapters,
            isBusy = isBusy,
            retryPlan = data.retryPlan,
            readyCounts = data.readyCounts,
            onBranchEdition = studioCallbacks.onBranchEdition,
            productionPlan = data.productionPlan,
            qualityReport = data.qualityReport,
            onDismiss = { showWorksHub = false },
            onOpenChapter = { cid ->
                showWorksHub = false
                onSelectChapter(cid)
            },
            onOpenDraftWorkbench = { cid ->
                showWorksHub = false
                if (cid == chapter.id) {
                    showDraftWorkbench = true
                } else {
                    pendingDraftChapterId = cid
                    onSelectChapter(cid)
                }
            },
            onOpenPublishCenter = { selected, allPrimaries ->
                showWorksHub = false
                publicationSelection = ComicPublicationSelection(selected, allPrimaries)
            },
            onCreateNew = {
                showWorksHub = false
                onCreateNewChapter()
            },
            onOpenBible = {
                showWorksHub = false
                showBibleSheet = true
            },
            onStartPlannedBatch = { nums, bg ->
                showWorksHub = false
                data.productionPlan?.let { studioCallbacks.onStartPlannedBatch(nums, bg, it) }
            },
            onRetryAllBookFailedPanels = studioCallbacks.onRetryAllBookFailedPanels,
            onDeleteChaptersRecoverably = studioCallbacks.onDeleteChaptersRecoverably,
            trashBatches = data.trashBatches,
            onRestoreDeletedChapters = studioCallbacks.onRestoreDeletedChapters,
            batchDeleteResult = studioCallbacks.batchDeleteResult,
            onClearBatchDeleteResult = studioCallbacks.onClearBatchDeleteResult,
            batchRestoreResult = studioCallbacks.batchRestoreResult,
            onClearBatchRestoreResult = studioCallbacks.onClearBatchRestoreResult,
            onSetPrimaryEdition = studioCallbacks.onSetPrimaryEdition,
            onUpdateEditionLabel = studioCallbacks.onUpdateEditionLabel,
            onNormalizePrimaryEditions = studioCallbacks.onNormalizePrimaryEditions,
            estimateBookRetryCostCny = studioCallbacks.estimateBookRetryCostCny,
            bookRetryReport = studioCallbacks.bookRetryReport,
            onClearBookRetryReport = studioCallbacks.onClearBookRetryReport,
        )
        }
    }

    publicationSelection?.let { selection ->
        ComicLibraryData(chapter.projectId, chapters, chapter.contentVersion, selection,
            onDismiss = { publicationSelection = null }, load = {
                selection.resolve(studioCallbacks.loadAllProjectChapters())
            }) { allChapters ->
        ComicPublishCenterDialog(
            projectTitle = projectTitle.ifBlank { chapter.title.ifBlank { "漫画发行包" } },
            chapters = allChapters,
            requireVision = studioCallbacks.requireVisionForPublication,
            isBusy = isBusy,
            onDismiss = { publicationSelection = null },
            onPickCustomCover = studioCallbacks.onPickAssetImage,
            onImportEditableBundle = studioCallbacks.onImportEditableBundleWithPolicy,
            onExportBundle = { action, config ->
                studioCallbacks.onExportPublishBundle(selection, action, config)
                publicationSelection = null
            }
        )
        }
    }

    inpaintTarget?.let { (panelId, initialTab) ->
        val targetPanel = chapter.panels.firstOrNull { it.id == panelId }
        if (targetPanel != null) {
            ComicInpaintAndCandidatesDialog(
                panel = targetPanel,
                initialTab = initialTab,
                isBusy = isBusy,
                onDismiss = { inpaintTarget = null },
                onSubmitRegionInpaint = { pId, mask, instr, hint ->
                    inpaintTarget = null
                    studioCallbacks.onSubmitRegionInpaint(pId, mask, instr, hint)
                },
                onGenerateCandidates = studioCallbacks.onGeneratePanelCandidates,
                onSelectCandidate = { pId, candId ->
                    inpaintTarget = null
                    studioCallbacks.onSelectPanelCandidate(pId, candId)
                }
            )
        }
    }

    if (showSnapshotsDialog) {
        val snaps = history?.first.orEmpty()
        AlertDialog(
            onDismissRequest = { showSnapshotsDialog = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("历史快照恢复", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (snaps.isEmpty()) {
                        Text("暂无历史操作快照（编辑对白、画幅、删格拆格时自动备份）。", fontSize = 12.5.sp, color = HuangguoColors.TextMuted)
                    } else {
                        snaps.take(8).forEach { snap ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(HuangguoColors.InsetSurface)
                                    .clickable {
                                        showSnapshotsDialog = false
                                        studioCallbacks.onRestoreSnapshot(snap.snapshotId)
                                    }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${snap.label}（${snap.panelCount}格）", modifier = Modifier.weight(1f), fontSize = 12.5.sp)
                                Text("恢复", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSnapshotsDialog = false }) { Text("关闭") }
            }
        )
    }

    if (showAspectDialog) {
        AlertDialog(
            onDismissRequest = { showAspectDialog = false },
            containerColor = HuangguoColors.SurfaceCard,
            title = { Text("统一切换本话分格画幅", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ComicPanelAspect.entries.forEach { aspect ->
                        val active = chapter.defaultAspect == aspect
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                                .clickable {
                                    showAspectDialog = false
                                    studioCallbacks.onUpdateChapterAspect(aspect, null)
                                }
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = aspect.ratioLabel + when (aspect) {
                                    ComicPanelAspect.WIDE_16_9 -> "（标准宽屏默认）"
                                    ComicPanelAspect.ULTRAWIDE_21_9 -> "（电影极宽银幕）"
                                    ComicPanelAspect.TALL_9_16 -> "（竖屏高冲击）"
                                    else -> ""
                                },
                                color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showAspectDialog = false }) { Text("取消") } }
        )
    }

    if (showAdvancedLayoutDialog) {
        val page = chapter.pages.firstOrNull { it.pageIndex == activePageIndex }
        if (page != null) {
            var tpl by remember(page) { mutableStateOf(page.layoutTemplate) }
            var doubleSpread by remember(page) { mutableStateOf(page.isDoubleSpread) }
            var borderless by remember(page) { mutableStateOf(page.borderless) }
            var bleedOut by remember(page) { mutableStateOf(page.bleedOut) }
            var gutterScale by remember(page) { mutableFloatStateOf(page.gutterScale) }
            var marginScale by remember(page) { mutableFloatStateOf(page.marginScale) }
            AlertDialog(
                onDismissRequest = { showAdvancedLayoutDialog = false },
                containerColor = HuangguoColors.SurfaceCard,
                title = { Text("第 ${page.pageIndex + 1} 页高级版式设计", fontWeight = FontWeight.Bold) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ComicPageLayoutTemplate.entries.forEach { t ->
                                WarmSelectablePill(label = t.label, selected = tpl == t, onClick = { tpl = t })
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            WarmSelectablePill(label = "双页跨页连幅", selected = doubleSpread, onClick = { doubleSpread = !doubleSpread })
                            WarmSelectablePill(label = "无边框通透", selected = borderless, onClick = { borderless = !borderless })
                            WarmSelectablePill(label = "全出血铺满", selected = bleedOut, onClick = { bleedOut = !bleedOut })
                        }
                        Text("分格槽间距比例：${String.format(Locale.US, "%.1fx", gutterScale)}", fontSize = 12.sp)
                        Slider(value = gutterScale, onValueChange = { gutterScale = it }, valueRange = 0f..2.0f, colors = warmPaperSliderColors())
                        Text("外页边距比例：${String.format(Locale.US, "%.1fx", marginScale)}", fontSize = 12.sp)
                        Slider(value = marginScale, onValueChange = { marginScale = it }, valueRange = 0f..2.0f, colors = warmPaperSliderColors())
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showAdvancedLayoutDialog = false
                            studioCallbacks.onUpdatePageAdvancedLayout(
                                page.pageIndex, tpl, doubleSpread, borderless, bleedOut,
                                page.customPanelWeights, gutterScale, marginScale
                            )
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = HuangguoColors.MangoGold)
                    ) { Text("应用排版", color = Color.White) }
                },
                dismissButton = {
                    TextButton(onClick = { showAdvancedLayoutDialog = false }) { Text("取消") }
                }
            )
        }
    }

    publicationChapter?.let { expected ->
        ComicPublicationDialog(expected, isBusy, onDismiss = { publicationChapter = null },
            onConfirm = { author, cover ->
                onPublicationSettings(expected, author, cover)
                publicationChapter = null
            })
    }
    insertTarget?.let { (expected, indexAfter) ->
        ComicInsertPanelDialog(expected, isBusy, initialIndex = indexAfter, onDismiss = { insertTarget = null },
            onConfirm = { panel, index ->
                onInsertPanel(expected, panel, index)
                insertTarget = null
            })
    }
    if (showOmnibus) {
        ComicOmnibusDialog(chapters, isBusy, initialTitle = projectTitle, onDismiss = { showOmnibus = false },
            onConfirm = { ids, title, pdf, cbz, includeCoverAndToc ->
                onExportOmnibus(ids, title, pdf, cbz, includeCoverAndToc)
                showOmnibus = false
            })
    }

    // 重命名章节弹窗
    if (showRenameDialog) {
        RenameChapterDialog(
            initialTitle = chapter.title,
            chapterNumber = chapter.chapterNumber,
            onDismiss = { showRenameDialog = false },
            onConfirm = { newTitle ->
                showRenameDialog = false
                onRenameChapter(newTitle)
            }
        )
    }

    // 删除本话二次确认弹窗
    if (showDeleteChapterConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteChapterConfirm = false },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "删除第${chapter.chapterNumber}话？",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "将永久删除「${chapter.title.ifBlank { "未命名漫画" }}」及其全部分格与已导出文件，此操作无法撤销。",
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteChapterConfirm = false
                        onDeleteChapter(chapter.id)
                    },
                    enabled = !isBusy,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.CrimsonHot,
                        contentColor = Color.White
                    )
                ) {
                    Text(text = "确认删除", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteChapterConfirm = false }) {
                    Text(text = "取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}
