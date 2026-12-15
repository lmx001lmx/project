package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.theme.HuangguoColors

enum class ChapterFidelityFilter(val label: String) {
    ALL("全部章节"),
    LOW_FIDELITY("低忠实度(<85%)"),
    PENDING_ADAPT("待拆解")
}

fun filterEpisodesByFidelity(
    episodes: List<Episode>,
    filter: ChapterFidelityFilter,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>
): List<Episode> = when (filter) {
    ChapterFidelityFilter.ALL -> episodes
    ChapterFidelityFilter.LOW_FIDELITY -> episodes.filter { ep ->
        val report = fidelityReportsByEpisode[ep.id]
        report != null && report.dialogueCoveragePercent < 85
    }
    ChapterFidelityFilter.PENDING_ADAPT -> episodes.filter { ep ->
        (episodeProgressById[ep.id]?.totalShots ?: 0) == 0
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChapterFidelityFilterBar(
    episodes: List<Episode>,
    selectedFilter: ChapterFidelityFilter,
    onSelectFilter: (ChapterFidelityFilter) -> Unit,
    fidelityReportsByEpisode: Map<String, NovelFidelityReport>,
    episodeProgressById: Map<String, EpisodeShotProgressRow>
) {
    val lowFidelityCount = episodes.count { ep ->
        val report = fidelityReportsByEpisode[ep.id]
        report != null && report.dialogueCoveragePercent < 85
    }
    val pendingAdaptCount = episodes.count { ep ->
        (episodeProgressById[ep.id]?.totalShots ?: 0) == 0
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "全书忠实度筛选",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChapterFidelityFilter.entries.forEach { filter ->
                val count = when (filter) {
                    ChapterFidelityFilter.ALL -> episodes.size
                    ChapterFidelityFilter.LOW_FIDELITY -> lowFidelityCount
                    ChapterFidelityFilter.PENDING_ADAPT -> pendingAdaptCount
                }
                ChipButton(
                    label = "${filter.label} ($count)",
                    selected = selectedFilter == filter
                ) {
                    onSelectFilter(filter)
                }
            }
        }
    }
}

@Composable
internal fun OriginalNovelQuickToggleButton(
    charCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.MangoGold)
            .border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "对照原著全文",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "${charCount}字",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun OriginalNovelTextDialog(
    episode: Episode,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "原著章节正文对照",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "${episode.title} · ${episode.sourceNovelText.length}字",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = episode.sourceNovelText.ifBlank { "本章暂未录入原著正文" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭对照", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold)
            }
        }
    )
}
