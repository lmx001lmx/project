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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.domain.ComicSearchPanel
import com.huangguo.drama.domain.ProjectGlobalSearchEngine
import com.huangguo.drama.domain.SearchScopeFilter
import com.huangguo.drama.domain.ShotSearchHit
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.theme.HuangguoColors
import java.util.Locale

/**
 * 全局跨章节分镜检索弹窗（Light Studio 极简浅色风格）。
 *
 * 支持关键词实时检索、范围/状态筛选芯片、结果计数、高亮摘要卡片及一键定位跳转。
 */
@Composable
fun ProjectGlobalSearchDialog(
    episodes: List<Episode>,
    shotsByEpisodeId: Map<String, List<StoryboardShot>>,
    reviewNotesByShotId: Map<String, String> = emptyMap(),
    characterNamesById: Map<String, String> = emptyMap(),
    sceneNamesById: Map<String, String> = emptyMap(),
    initialQuery: String = "",
    initialFilter: SearchScopeFilter = SearchScopeFilter.ALL,
    maxResults: Int = 100,
    isLoading: Boolean = false,
    loadError: String? = null,
    onRetry: () -> Unit = {},
    onDismiss: () -> Unit,
    comicPanels: List<ComicSearchPanel>,
    onSelectComic: (String, String) -> Unit,
    onSelectHit: (episodeId: String, shotId: String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var selectedFilter by rememberSaveable { mutableStateOf(initialFilter) }

    val hits = remember(
        comicPanels,
        episodes,
        shotsByEpisodeId,
        reviewNotesByShotId,
        characterNamesById,
        sceneNamesById,
        query,
        selectedFilter,
        maxResults
    ) {
        ProjectGlobalSearchEngine.searchProjectShots(
            comicPanels = comicPanels,
            episodes = episodes,
            shotsByEpisodeId = shotsByEpisodeId,
            reviewNotesByShotId = reviewNotesByShotId,
            query = query,
            filter = selectedFilter,
            maxResults = maxResults,
            characterNamesById = characterNamesById,
            sceneNamesById = sceneNamesById
        )
    }

    val highlightTokens = remember(query) {
        ProjectGlobalSearchEngine.tokenizeQuery(query)
    }

    val isBrowseFilter = selectedFilter == SearchScopeFilter.PENDING ||
        selectedFilter == SearchScopeFilter.FAILED ||
        selectedFilter == SearchScopeFilter.HAS_REVIEW_NOTE

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .imePadding(),
            shape = RoundedCornerShape(20.dp),
            color = HuangguoColors.SurfaceCard,
            tonalElevation = 0.dp,
            shadowElevation = 12.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(20.dp))
                    .padding(16.dp)
            ) {
                if (isLoading) {
                    androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text("正在读取漫画分格…")
                }
                loadError?.let { message ->
                    Text(message, color = HuangguoColors.TextMuted)
                    TextButton(onClick = onRetry) { Text("重试读取漫画") }
                }
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "跨章节全局搜索",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = HuangguoColors.TextPrimary
                        )
                        Text(
                            text = "漫画 ${comicPanels.size} 格 · 分镜 ${episodes.size} 章",
                            fontSize = 12.sp,
                            color = HuangguoColors.TextMuted
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Search input bar
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    placeholder = {
                        Text(
                            text = "搜索台词、画面提示词、角色、场景、批注…",
                            fontSize = 13.sp,
                            color = HuangguoColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "搜索",
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "清空",
                                    tint = HuangguoColors.TextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = HuangguoColors.InsetSurface,
                        unfocusedContainerColor = HuangguoColors.InsetSurface,
                        focusedBorderColor = HuangguoColors.MangoGold,
                        unfocusedBorderColor = HuangguoColors.BorderSubtle,
                        focusedTextColor = HuangguoColors.TextPrimary,
                        unfocusedTextColor = HuangguoColors.TextPrimary,
                        cursorColor = HuangguoColors.MangoGold
                    )
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Horizontal scope filter chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SearchScopeFilter.entries.forEach { scope ->
                        val selected = scope == selectedFilter
                        SearchScopeChip(
                            label = scope.label,
                            selected = selected,
                            onClick = { selectedFilter = scope }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Result count bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val countText = when {
                        query.isBlank() && !isBrowseFilter -> "输入关键词或选择状态筛选项"
                        hits.size >= maxResults -> "显示前 $maxResults 条匹配结果"
                        else -> "共找到 ${hits.size} 条匹配结果"
                    }
                    Text(
                        text = countText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = HuangguoColors.TextSecondary
                    )
                    if (query.isNotBlank() || selectedFilter != SearchScopeFilter.ALL) {
                        Text(
                            text = "重置",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = HuangguoColors.MangoGold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    query = ""
                                    selectedFilter = SearchScopeFilter.ALL
                                }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Hit list or empty state
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp, max = 440.dp)
                ) {
                    when {
                        query.isBlank() && !isBrowseFilter -> {
                            SearchEmptyGuideState(
                                onPickQuickFilter = { selectedFilter = it }
                            )
                        }

                        hits.isEmpty() && !isLoading && loadError == null -> {
                            SearchNoMatchState(
                                query = query,
                                filterLabel = selectedFilter.label,
                                onReset = {
                                    query = ""
                                    selectedFilter = SearchScopeFilter.ALL
                                }
                            )
                        }

                        else -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(vertical = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(
                                    items = hits,
                                    key = { "${it.isComic}:${it.episodeId.length}:${it.episodeId}:${it.shotId}" }
                                ) { hit ->
                                    ShotSearchHitCard(
                                        hit = hit,
                                        highlightTokens = highlightTokens,
                                        onClick = {
                                            if (hit.isComic) onSelectComic(hit.episodeId, hit.shotId)
                                            else onSelectHit(hit.episodeId, hit.shotId)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchScopeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (selected) HuangguoColors.MangoGold else HuangguoColors.InsetSurface
    val borderColor = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
    val textColor = if (selected) Color.White else HuangguoColors.TextSecondary

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
private fun ShotSearchHitCard(
    hit: ShotSearchHit,
    highlightTokens: List<String>,
    onClick: () -> Unit
) {
    val badgeText = if (hit.isComic) {
        "第 ${hit.episodeNumber} 话 · 第 ${hit.shotNumber} 格"
    } else ProjectGlobalSearchEngine.formatEpisodeShotBadge(
        episodeNumber = hit.episodeNumber,
        shotNumber = hit.shotNumber
    )
    val (statusBg, statusInk) = resolveStatusColors(hit.statusLabel)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // EP03 · 镜05 pill
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = badgeText,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = HuangguoColors.MangoGold
                )
            }

            if (hit.episodeTitle.isNotBlank()) {
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = hit.episodeTitle,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = HuangguoColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.width(6.dp))

            // Status badge
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(statusBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = hit.statusLabel,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusInk
                )
            }
        }

        Spacer(modifier = Modifier.height(7.dp))

        // Matched field badge + review note pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = hit.matchedFieldLabel,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.TextSecondary
                )
            }

            if (hit.hasReviewNote) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.WarningSoftBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = "有审片批注",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = HuangguoColors.WarningInk
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "跳转",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = HuangguoColors.MangoGold
                )
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "打开搜索结果",
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        if (hit.snippet.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = buildHighlightedSnippet(hit.snippet, highlightTokens),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = HuangguoColors.TextSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchEmptyGuideState(
    onPickQuickFilter: (SearchScopeFilter) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = HuangguoColors.TextMuted,
            modifier = Modifier.size(32.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "输入中英文关键词，支持空格多词联合定位",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = HuangguoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "或直接点选下方快捷筛选查看问题镜与批注镜",
            fontSize = 12.sp,
            color = HuangguoColors.TextMuted
        )
        Spacer(modifier = Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchScopeChip(
                label = SearchScopeFilter.PENDING.label,
                selected = false,
                onClick = { onPickQuickFilter(SearchScopeFilter.PENDING) }
            )
            SearchScopeChip(
                label = SearchScopeFilter.FAILED.label,
                selected = false,
                onClick = { onPickQuickFilter(SearchScopeFilter.FAILED) }
            )
            SearchScopeChip(
                label = SearchScopeFilter.HAS_REVIEW_NOTE.label,
                selected = false,
                onClick = { onPickQuickFilter(SearchScopeFilter.HAS_REVIEW_NOTE) }
            )
        }
    }
}

@Composable
private fun SearchNoMatchState(
    query: String,
    filterLabel: String,
    onReset: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 32.dp, horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "未找到匹配结果",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = HuangguoColors.TextPrimary
        )
        Spacer(modifier = Modifier.height(4.dp))
        val hint = if (query.isNotBlank()) {
            "在「$filterLabel」范围内未命中「$query」"
        } else {
            "当前「$filterLabel」下暂无符合条件的结果"
        }
        Text(
            text = hint,
            fontSize = 12.sp,
            color = HuangguoColors.TextMuted
        )
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(onClick = onReset) {
            Text(
                text = "清除筛选条件",
                color = HuangguoColors.MangoGold,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

private fun resolveStatusColors(statusLabel: String): Pair<Color, Color> = when (statusLabel) {
    ShotStatus.COMPLETED.label -> HuangguoColors.SuccessSoftBg to HuangguoColors.EmeraldDone
    ShotStatus.FAILED.label -> HuangguoColors.ErrorSoftBg to HuangguoColors.ErrorInk
    ShotStatus.DRAFT.label -> HuangguoColors.SurfaceElevated to HuangguoColors.TextSecondary
    else -> HuangguoColors.InfoSoftBg to HuangguoColors.SkyProcessing
}

private fun buildHighlightedSnippet(
    snippet: String,
    tokens: List<String>
): AnnotatedString {
    if (snippet.isEmpty() || tokens.isEmpty()) return AnnotatedString(snippet)
    val lowerSnippet = snippet.lowercase(Locale.ROOT)
    val highlightStyle = SpanStyle(
        color = HuangguoColors.MangoGold,
        background = HuangguoColors.AccentSoftBg,
        fontWeight = FontWeight.Bold
    )

    return buildAnnotatedString {
        append(snippet)
        for (token in tokens) {
            val lowerToken = token.lowercase(Locale.ROOT)
            if (lowerToken.isEmpty()) continue
            var startIndex = lowerSnippet.indexOf(lowerToken)
            while (startIndex >= 0) {
                val endIndex = (startIndex + lowerToken.length).coerceAtMost(snippet.length)
                addStyle(highlightStyle, startIndex, endIndex)
                startIndex = lowerSnippet.indexOf(lowerToken, startIndex = endIndex)
            }
        }
    }
}
