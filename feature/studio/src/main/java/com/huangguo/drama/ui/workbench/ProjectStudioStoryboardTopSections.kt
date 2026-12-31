package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.Episode

internal fun LazyListScope.storyboardEpisodeToolsSection(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    onStatusMessage: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    chapterLocked: Boolean,
    chapterLockEnabled: Boolean,
    onChapterLockClick: () -> Unit,
    shotStatusFilter: String,
    onShotStatusFilterChange: (String) -> Unit,
    unresolvedReviewShotIds: Set<String>,
    showSnapshotsPanel: Boolean,
    onShowSnapshotsPanelChange: (Boolean) -> Unit,
    episodeSnapshots: List<EpisodeSnapshot>,
    snapshotLabelDraft: String,
    onSnapshotLabelDraftChange: (String) -> Unit,
    isSavingSnapshot: Boolean,
    isRestoringSnapshot: Boolean,
    onSaveSnapshot: (String) -> Unit,
    onRestoreSnapshot: (String) -> Unit,
    onDeleteSnapshot: (String) -> Unit,
    showBatchReplacePanel: Boolean,
    onShowBatchReplacePanelChange: (Boolean) -> Unit,
    batchFindText: String,
    onBatchFindTextChange: (String) -> Unit,
    batchReplaceText: String,
    onBatchReplaceTextChange: (String) -> Unit,
    batchReplaceScope: BatchReplaceFieldScope,
    onBatchReplaceScopeChange: (BatchReplaceFieldScope) -> Unit,
    batchReplaceWholeBook: Boolean,
    onBatchReplaceWholeBookChange: (Boolean) -> Unit,
    isBatchReplacing: Boolean,
    batchReplacePreview: BatchReplacePreview?,
    onPreviewBatchReplace: (String?, String, String, BatchReplaceFieldScope) -> Unit,
    onApplyBatchReplace: (String?, String, String, BatchReplaceFieldScope) -> Unit,
) {
    item(key = "episode_quick_nav_sb") {
        EpisodeQuickNavigatorBar(
            episodes = episodes,
            selectedEpisodeId = selectedEpisodeId,
            onSelectEpisode = onSelectEpisode,
            onStatusMessage = onStatusMessage,
            episodeProgressById = episodeProgressById
        )
    }
    item(key = "shot_status_filter_row") {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                "ALL" to "全部",
                "PENDING" to "待出片",
                "FAILED" to "失败",
                "BOOK_FAILED" to "全书失败",
                "BOOK_AGNES" to "全书 Agnes",
                "LOCKED" to "已锁定",
                "NEEDS_REVIEW" to "仅看待返修 (${unresolvedReviewShotIds.size})"
            ).forEach { (filterKey, filterLabel) ->
                ChipButton(
                    label = filterLabel,
                    selected = shotStatusFilter == filterKey
                ) {
                    onShotStatusFilterChange(filterKey)
                }
            }
            ChipButton(
                label = if (chapterLocked) "解锁本章" else "锁定本章定稿",
                selected = chapterLocked,
                enabled = chapterLockEnabled,
                onClick = onChapterLockClick
            )
            ChipButton(
                label = "历史快照",
                selected = showSnapshotsPanel
            ) {
                onShowSnapshotsPanelChange(!showSnapshotsPanel)
            }
            ChipButton(
                label = "批量替换",
                selected = showBatchReplacePanel
            ) {
                onShowBatchReplacePanelChange(!showBatchReplacePanel)
            }
        }
    }
    if (showSnapshotsPanel) {
        item(key = "episode_snapshots_panel") {
            EpisodeSnapshotsPanel(
                selectedEpisodeId = selectedEpisodeId,
                episodeSnapshots = episodeSnapshots,
                snapshotLabelDraft = snapshotLabelDraft,
                onSnapshotLabelDraftChange = onSnapshotLabelDraftChange,
                isSavingSnapshot = isSavingSnapshot,
                isRestoringSnapshot = isRestoringSnapshot,
                onSaveSnapshot = onSaveSnapshot,
                onRestoreSnapshot = onRestoreSnapshot,
                onDeleteSnapshot = onDeleteSnapshot
            )
        }
    }
    if (showBatchReplacePanel) {
        item(key = "batch_replace_panel") {
            BatchReplacePanel(
                selectedEpisodeId = selectedEpisodeId,
                batchFindText = batchFindText,
                onBatchFindTextChange = onBatchFindTextChange,
                batchReplaceText = batchReplaceText,
                onBatchReplaceTextChange = onBatchReplaceTextChange,
                batchReplaceScope = batchReplaceScope,
                onBatchReplaceScopeChange = onBatchReplaceScopeChange,
                batchReplaceWholeBook = batchReplaceWholeBook,
                onBatchReplaceWholeBookChange = onBatchReplaceWholeBookChange,
                isBatchReplacing = isBatchReplacing,
                batchReplacePreview = batchReplacePreview,
                onPreviewBatchReplace = onPreviewBatchReplace,
                onApplyBatchReplace = onApplyBatchReplace
            )
        }
    }
}
