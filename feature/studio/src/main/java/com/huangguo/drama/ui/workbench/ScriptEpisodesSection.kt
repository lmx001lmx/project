package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoColors

internal fun LazyListScope.scriptEpisodesSection(
    episodes: List<Episode>,
    filteredEpisodes: List<Episode>,
    unadaptedEpisodeIds: List<String>,
    chapterFidelityFilter: ChapterFidelityFilter,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    showBatchManageEpisodes: Boolean,
    onToggleBatchManageEpisodes: () -> Unit,
    selectedDeleteEpIds: Set<String>,
    onToggleSelectEpisode: (String) -> Unit,
    onClearSelection: () -> Unit,
    isBatchDeletingEpisodes: Boolean,
    faithfulTargetShots: Int,
    onEnqueueBackgroundBatchAdapt: ((episodeIds: List<String>, targetShotCount: Int) -> Unit)?,
    onBatchDeleteEpisodes: (List<String>) -> Unit,
    isContinuingNext: Boolean,
    isGenerating: Boolean,
    onContinueNext: () -> Unit,
    onSelectFidelityFilter: (ChapterFidelityFilter) -> Unit,
    onJumpToStoryboard: (String) -> Unit,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)?
) {
    item(key = "episodes_section_header") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "已生成剧集 (${episodes.size})",
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ChipButton(
                    label = if (showBatchManageEpisodes) "收起批量管理" else "批量管理章节",
                    selected = showBatchManageEpisodes,
                    enabled = episodes.isNotEmpty()
                ) {
                    onToggleBatchManageEpisodes()
                }
                ChipButton(
                    label = if (isContinuingNext) "续写中..." else "续写下一集",
                    selected = episodes.isNotEmpty(),
                    enabled = episodes.isNotEmpty() && !isContinuingNext && !isGenerating
                ) {
                    onContinueNext()
                }
            }
        }
        if (showBatchManageEpisodes && episodes.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            EpisodeBatchManagePanel(
                episodes = episodes,
                unadaptedEpisodeIds = unadaptedEpisodeIds,
                selectedDeleteEpIds = selectedDeleteEpIds,
                onToggleSelectEpisode = onToggleSelectEpisode,
                isBatchDeletingEpisodes = isBatchDeletingEpisodes,
                faithfulTargetShots = faithfulTargetShots,
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt,
                onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                onClearSelection = onClearSelection
            )
        }
    }

    if (episodes.isNotEmpty()) {
        item(key = "chapter_fidelity_filter_bar") {
            ChapterFidelityFilterBar(
                episodes = episodes,
                selectedFilter = chapterFidelityFilter,
                onSelectFilter = onSelectFidelityFilter,
                fidelityReportsByEpisode = fidelityReportsByEpisode,
                episodeProgressById = episodeProgressById
            )
        }
    }

    if (filteredEpisodes.isEmpty() && episodes.isNotEmpty()) {
        item(key = "chapter_fidelity_filter_empty") {
            Text(
                text = "当前筛选「${chapterFidelityFilter.label}」暂无匹配章节，可切换回「全部章节」查看。",
                color = HuangguoColors.TextMuted,
                fontSize = 12.sp,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
    } else {
        itemsIndexed(filteredEpisodes, key = { _, ep -> ep.id }) { epIndex, ep ->
            val actualIndex = episodes.indexOfFirst { it.id == ep.id }.takeIf { it >= 0 } ?: epIndex
            EpisodeListItemCard(
                epIndex = actualIndex,
                ep = ep,
                totalEpisodes = episodes.size,
                onJumpToStoryboard = onJumpToStoryboard,
                onMoveEpisode = if (chapterFidelityFilter == ChapterFidelityFilter.ALL) onMoveEpisode else null
            )
        }
    }
}
