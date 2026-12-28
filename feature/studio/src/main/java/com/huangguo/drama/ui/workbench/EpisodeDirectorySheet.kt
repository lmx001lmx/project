package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.launch

private enum class EpisodeDirectoryFilter(val label: String) {
    ALL("全部"),
    UNEXPORTED("未导出"),
    PENDING("待出片"),
    FAILED("有失败")
}

private data class EpisodeRangeTab(
    val label: String,
    val startIndex: Int,
    val endIndexInclusive: Int
)

@Composable
internal fun EpisodeDirectorySheet(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onSelectEpisode: (String) -> Unit,
    onJumpFirstUnexported: () -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var activeFilter by remember { mutableStateOf(EpisodeDirectoryFilter.ALL) }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()

    val unexportedCount = remember(episodes) {
        episodes.count { it.exportedComicPath.isBlank() }
    }
    val pendingCount = remember(episodes, episodeProgressById) {
        episodes.count { ep ->
            val row = episodeProgressById[ep.id]
            row == null || row.totalShots == 0 || row.completedShots < row.totalShots
        }
    }
    val failedCount = remember(episodes, episodeProgressById) {
        episodes.count { ep -> (episodeProgressById[ep.id]?.failedShots ?: 0) > 0 }
    }

    val filteredEpisodes = remember(episodes, searchQuery, activeFilter, episodeProgressById) {
        val q = searchQuery.trim()
        episodes.filter { ep ->
            val matchesFilter = when (activeFilter) {
                EpisodeDirectoryFilter.ALL -> true
                EpisodeDirectoryFilter.UNEXPORTED -> ep.exportedComicPath.isBlank()
                EpisodeDirectoryFilter.PENDING -> {
                    val row = episodeProgressById[ep.id]
                    row == null || row.totalShots == 0 || row.completedShots < row.totalShots
                }
                EpisodeDirectoryFilter.FAILED -> (episodeProgressById[ep.id]?.failedShots ?: 0) > 0
            }
            if (!matchesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            ep.title.contains(q, ignoreCase = true) ||
                "第${ep.episodeNumber}章".contains(q, ignoreCase = true) ||
                "第${ep.episodeNumber}话".contains(q, ignoreCase = true) ||
                ep.episodeNumber.toString().contains(q)
        }
    }

    val chunkSize = if (filteredEpisodes.size > 100) 50 else 20
    val rangeTabs = remember(filteredEpisodes, chunkSize) {
        if (filteredEpisodes.size <= chunkSize) {
            emptyList()
        } else {
            val tabs = mutableListOf<EpisodeRangeTab>()
            var start = 0
            while (start < filteredEpisodes.size) {
                val end = (start + chunkSize - 1).coerceAtMost(filteredEpisodes.lastIndex)
                val firstNum = filteredEpisodes[start].episodeNumber
                val lastNum = filteredEpisodes[end].episodeNumber
                tabs.add(
                    EpisodeRangeTab(
                        label = "$firstNum-$lastNum",
                        startIndex = start,
                        endIndexInclusive = end
                    )
                )
                start += chunkSize
            }
            tabs
        }
    }

    val activeRangeIndex by remember(rangeTabs, gridState) {
        derivedStateOf {
            if (rangeTabs.isEmpty()) -1
            else {
                val firstVisible = gridState.firstVisibleItemIndex
                rangeTabs.indexOfFirst { firstVisible in it.startIndex..it.endIndexInclusive }
                    .takeIf { it >= 0 } ?: 0
            }
        }
    }

    // Auto-scroll to the currently selected chapter when the sheet opens.
    LaunchedEffect(Unit) {
        val targetIndex = filteredEpisodes.indexOfFirst { it.id == selectedEpisodeId }
        if (targetIndex >= 0) {
            gridState.scrollToItem((targetIndex - 4).coerceAtLeast(0))
        }
    }

    StudioBottomSheet(onDismiss = onDismiss, expandedWidth = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "章节目录",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "共 ${episodes.size} 章 · 未导出 $unexportedCount 章",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
                if (unexportedCount > 0) {
                    ChipButton(
                        label = "首个未导出",
                        selected = false,
                        onClick = {
                            onJumpFirstUnexported()
                            onDismiss()
                        }
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭目录",
                        tint = HuangguoColors.TextSecondary
                    )
                }
            }

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索章号或标题", fontSize = 13.sp, color = HuangguoColors.TextMuted) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空搜索",
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                } else null,
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val filterItems = listOf(
                    EpisodeDirectoryFilter.ALL to "全部 (${episodes.size})",
                    EpisodeDirectoryFilter.UNEXPORTED to "未导出 ($unexportedCount)",
                    EpisodeDirectoryFilter.PENDING to "待出片 ($pendingCount)",
                    EpisodeDirectoryFilter.FAILED to "有失败 ($failedCount)"
                )
                filterItems.forEach { (filter, label) ->
                    if (filter != EpisodeDirectoryFilter.FAILED || failedCount > 0 || activeFilter == filter) {
                        ChipButton(
                            label = label,
                            selected = activeFilter == filter,
                            onClick = {
                                activeFilter = filter
                                scope.launch { gridState.scrollToItem(0) }
                            }
                        )
                    }
                }
            }

            if (rangeTabs.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(rangeTabs, key = { _, tab -> "${tab.startIndex}_${tab.endIndexInclusive}" }) { idx, tab ->
                        val isActive = idx == activeRangeIndex
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isActive) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                                .border(
                                    width = 1.dp,
                                    color = if (isActive) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable {
                                    scope.launch { gridState.animateScrollToItem(tab.startIndex) }
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = tab.label,
                                color = if (isActive) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 11.sp,
                                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
            }

            if (filteredEpisodes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(160.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "没有匹配的章节",
                        color = HuangguoColors.TextMuted,
                        fontSize = 13.sp
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 180.dp, max = 380.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(filteredEpisodes, key = { it.id }) { ep ->
                        EpisodeDirectoryGridCell(
                            episode = ep,
                            progress = episodeProgressById[ep.id],
                            isSelected = ep.id == selectedEpisodeId,
                            onClick = {
                                onSelectEpisode(ep.id)
                                onDismiss()
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EpisodeLegendDot(color = HuangguoColors.EmeraldDone, label = "已导出")
                EpisodeLegendDot(color = HuangguoColors.CrimsonHot, label = "有失败分镜")
                Text(
                    text = "点击章节即跳转",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun EpisodeDirectoryGridCell(
    episode: Episode,
    progress: EpisodeShotProgressRow?,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val totalShots = progress?.totalShots ?: 0
    val completedShots = progress?.completedShots ?: 0
    val failedShots = progress?.failedShots ?: 0
    val isExported = episode.exportedComicPath.isNotBlank()
    val progressFraction = if (totalShots > 0) (completedShots.toFloat() / totalShots.toFloat()).coerceIn(0f, 1f) else 0f

    val bgColor = when {
        isSelected -> HuangguoColors.MangoGold
        failedShots > 0 -> HuangguoColors.ErrorSoftBg
        isExported -> HuangguoColors.SuccessSoftBg
        else -> HuangguoColors.SurfaceElevated
    }
    val borderColor = when {
        isSelected -> HuangguoColors.MangoGold
        failedShots > 0 -> HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
        isExported -> HuangguoColors.EmeraldDone.copy(alpha = 0.35f)
        else -> HuangguoColors.BorderSubtle
    }
    val primaryTextColor = if (isSelected) Color.White else HuangguoColors.TextPrimary
    val secondaryTextColor = when {
        isSelected -> Color.White.copy(alpha = 0.88f)
        failedShots > 0 -> HuangguoColors.CrimsonHot
        totalShots > 0 && completedShots >= totalShots -> HuangguoColors.EmeraldDone
        else -> HuangguoColors.TextMuted
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .semantics { selected = isSelected }
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp)
    ) {
        if (failedShots > 0 || isExported) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isSelected -> Color.White
                            failedShots > 0 -> HuangguoColors.CrimsonHot
                            else -> HuangguoColors.EmeraldDone
                        }
                    )
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = "第${episode.episodeNumber}章",
                color = primaryTextColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = if (totalShots > 0) "$completedShots/$totalShots" else "未拆镜",
                color = secondaryTextColor,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (isSelected) Color.White.copy(alpha = 0.28f) else HuangguoColors.BorderSubtle)
            ) {
                if (progressFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                when {
                                    isSelected -> Color.White
                                    failedShots > 0 -> HuangguoColors.CrimsonHot
                                    else -> HuangguoColors.EmeraldDone
                                }
                            )
                    )
                }
            }
        }
    }
}

@Composable
private fun EpisodeLegendDot(color: Color, label: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            text = label,
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp
        )
    }
}
