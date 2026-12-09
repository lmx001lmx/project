package com.huangguo.drama.ui.theater

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.ui.components.DramaPosterArtwork
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
fun TheaterScreen(
    dramas: List<TheaterDramaItem>,
    onPlayDrama: (TheaterDramaItem) -> Unit,
    onToggleFollow: (TheaterDramaItem) -> Unit,
    onRemixToWorkbench: (TheaterDramaItem) -> Unit,
    onGoToWorkbench: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedGenre by remember { mutableStateOf(DramaGenre.ALL) }

    val filteredDramas = remember(dramas, searchQuery, selectedGenre) {
        dramas.filter { item ->
            val matchGenre = when (selectedGenre) {
                DramaGenre.ALL -> true
                DramaGenre.MY_WORKS -> item.isUserCreated
                else -> item.genre == selectedGenre
            }
            val q = searchQuery.trim()
            val matchSearch = q.isEmpty() ||
                item.title.contains(q, ignoreCase = true) ||
                item.subtitle.contains(q, ignoreCase = true) ||
                item.modelBadge.contains(q, ignoreCase = true) ||
                item.tags.any { it.contains(q, ignoreCase = true) }
            matchGenre && matchSearch
        }.sortedByDescending { it.isUserCreated }
    }

    val orderedGenres = remember {
        listOf(DramaGenre.ALL, DramaGenre.MY_WORKS) +
            DramaGenre.entries.filter { it != DramaGenre.ALL && it != DramaGenre.MY_WORKS }
    }

    val heroDramas = remember(dramas) { dramas.take(4) }
    val rankingDramas = remember(dramas) {
        dramas.filter { (it.rankNumber ?: 0) > 0 }.sortedBy { it.rankNumber }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        // Brand Top Bar + Search
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(HuangguoColors.MangoGradient),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "果",
                                color = Color(0xFF1A1000),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "黄果短剧",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "AI工场",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color(0xFF281E06))
                                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Text(
                                text = "免费竖屏追剧 · 多模型短剧创作",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(20.dp))
                            .clickable { onGoToWorkbench() }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.MovieCreation,
                            contentDescription = null,
                            tint = HuangguoColors.MangoGold,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "拍短剧",
                            color = HuangguoColors.MangoGold,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Search bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "搜索",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "搜剧名、题材、Seedance / 可灵 / 海螺AI作品...",
                                color = HuangguoColors.TextMuted,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            singleLine = true,
                            cursorBrush = SolidColor(HuangguoColors.MangoGold),
                            textStyle = TextStyle(color = HuangguoColors.TextPrimary, fontSize = 13.sp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Clear,
                                contentDescription = "清除",
                                tint = HuangguoColors.TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        // Featured Hero Banner Carousel
        if (heroDramas.isNotEmpty() && searchQuery.isBlank() && selectedGenre == DramaGenre.ALL) {
            item {
                HeroFeaturedCarousel(
                    items = heroDramas,
                    onPlay = onPlayDrama,
                    onRemix = onRemixToWorkbench
                )
            }
        }

        // Genre Filter Chips
        item {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(orderedGenres, key = { it.name }) { genre ->
                    val active = genre == selectedGenre
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(
                                if (active) HuangguoColors.MangoGradient
                                else Brush.linearGradient(listOf(HuangguoColors.SurfaceCard, HuangguoColors.SurfaceCard))
                            )
                            .border(
                                width = 1.dp,
                                color = if (active) Color.Transparent else HuangguoColors.BorderSubtle,
                                shape = RoundedCornerShape(20.dp)
                            )
                            .clickable { selectedGenre = genre }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = genre.label,
                            color = if (active) Color(0xFF1A1000) else HuangguoColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        if (selectedGenre == DramaGenre.MY_WORKS) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF281E06))
                        .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = HuangguoIcons.AutoAwesome,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "工作台发布的作品将自动同步至此",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // Hot Rankings Horizontal Strip
        if (rankingDramas.isNotEmpty() && searchQuery.isBlank() && selectedGenre == DramaGenre.ALL) {
            item {
                Column(modifier = Modifier.padding(top = 4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = HuangguoIcons.Whatshot,
                                contentDescription = null,
                                tint = HuangguoColors.CrimsonHot,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "热播飙升榜",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = "AI 实时热度更新",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(rankingDramas, key = { idx, drama -> "rank_${drama.id}_$idx" }) { _, drama ->
                            Column(
                                modifier = Modifier
                                    .width(126.dp)
                                    .clickable { onPlayDrama(drama) }
                            ) {
                                DramaPosterArtwork(
                                    title = drama.title,
                                    modelBadge = drama.modelBadge,
                                    episodeLabel = drama.hotScoreLabel.ifBlank { "热播中" },
                                    rating = drama.rating,
                                    colorStart = drama.coverPaletteStart,
                                    colorEnd = drama.coverPaletteEnd,
                                    rankNumber = drama.rankNumber,
                                    isUserCreated = drama.isUserCreated,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(0.72f)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Grid Section Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (selectedGenre == DramaGenre.ALL) "精选短剧片单" else "${selectedGenre.label} 专区",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "共 ${filteredDramas.size} 部",
                    color = HuangguoColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        }

        if (filteredDramas.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "暂无匹配短剧",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "去「工作台」用第三方视频模型生成一部爆款吧！",
                        color = HuangguoColors.TextMuted,
                        fontSize = 12.sp
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (searchQuery.isNotBlank() || selectedGenre != DramaGenre.ALL) {
                            Text(
                                text = "重置筛选",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.SurfaceCard)
                                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                    .clickable {
                                        searchQuery = ""
                                        selectedGenre = DramaGenre.ALL
                                    }
                                    .padding(horizontal = 16.dp, vertical = 11.dp)
                            )
                        }
                        MangoGradientButton(
                            text = "立即前往工作台",
                            onClick = onGoToWorkbench
                        )
                    }
                }
            }
        } else {
            val rows = filteredDramas.chunked(2)
            itemsIndexed(rows, key = { rowIdx, pair -> "row_${rowIdx}_${pair.joinToString("_") { it.id }}" }) { _, pair ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    pair.forEach { drama ->
                        val safeUpdated = drama.updatedEpisodes.coerceAtLeast(0)
                        val safeTotal = drama.totalEpisodes.coerceAtLeast(safeUpdated)
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.SurfaceDark)
                                .border(
                                    width = if (drama.isUserCreated) 1.dp else 0.dp,
                                    color = if (drama.isUserCreated) HuangguoColors.MangoGold.copy(alpha = 0.65f) else Color.Transparent,
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable { onPlayDrama(drama) }
                        ) {
                            DramaPosterArtwork(
                                title = drama.title,
                                modelBadge = drama.modelBadge,
                                episodeLabel = "更新至${safeUpdated}集 / 共${safeTotal}集",
                                rating = drama.rating,
                                colorStart = drama.coverPaletteStart,
                                colorEnd = drama.coverPaletteEnd,
                                rankNumber = drama.rankNumber,
                                isUserCreated = drama.isUserCreated,
                                isFollowed = drama.isFollowed,
                                onToggleFollow = { onToggleFollow(drama) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.75f)
                            )
                            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                                if (drama.isUserCreated) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(bottom = 5.dp)
                                    ) {
                                        Text(
                                            text = "自制AI成片",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(Color(0xFF281E06))
                                                .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.85f), RoundedCornerShape(6.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                        if (safeUpdated > 0) {
                                            Text(
                                                text = "已出片",
                                                color = Color(0xFF86EFAC),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(Color(0xFF052E16))
                                                    .border(1.dp, Color(0xFF22C55E).copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                }
                                Text(
                                    text = drama.subtitle.ifBlank { drama.genre.label },
                                    color = HuangguoColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 15.sp
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = drama.genre.label,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 10.sp
                                    )
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF251C06))
                                            .clickable { onRemixToWorkbench(drama) }
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = HuangguoIcons.AutoAwesome,
                                            contentDescription = null,
                                            tint = HuangguoColors.MangoGold,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "二创",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroFeaturedCarousel(
    items: List<TheaterDramaItem>,
    onPlay: (TheaterDramaItem) -> Unit,
    onRemix: (TheaterDramaItem) -> Unit
) {
    if (items.isEmpty()) return
    val pagerState = rememberPagerState(pageCount = { items.size })
    LaunchedEffect(items.size) {
        if (items.size > 1) {
            while (isActive) {
                delay(4500L)
                val next = (pagerState.currentPage + 1) % items.size
                try {
                    pagerState.animateScrollToPage(next)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            contentPadding = PaddingValues(horizontal = 16.dp),
            pageSpacing = 12.dp
        ) { page ->
            val item = items.getOrNull(page) ?: return@HorizontalPager
            val startCol = if (item.coverPaletteStart == 0L) HuangguoColors.MangoGold else Color(item.coverPaletteStart)
            val endCol = if (item.coverPaletteEnd == 0L) HuangguoColors.FlameOrange else Color(item.coverPaletteEnd)
            val heroMetaLabel = listOf(item.modelBadge, item.hotScoreLabel)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { "AI短剧" }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(198.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                startCol.copy(alpha = 0.8f),
                                endCol.copy(alpha = 0.9f),
                                Color(0xFF0E1018)
                            )
                        )
                    )
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(18.dp))
                    .clickable { onPlay(item) }
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "今日强推",
                            color = Color(0xFF1A1000),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(HuangguoColors.MangoGold)
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                        Text(
                            text = heroMetaLabel,
                            color = Color(0xFFFDE68A),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0x66000000))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                        if (item.isUserCreated) {
                            Text(
                                text = "自制AI成片",
                                color = HuangguoColors.MangoGold,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xCC281E06))
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.8f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                            )
                        }
                    }

                    Column {
                        Text(
                            text = item.title.ifBlank { "未命名短剧" },
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = item.subtitle.ifBlank { item.genre.label },
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MangoGradientButton(
                            text = "立即追剧",
                            onClick = { onPlay(item) },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = Color(0xFF1A1000),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x880B0D14))
                                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                                .clickable { onRemix(item) }
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "工作台二创",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center
        ) {
            repeat(items.size) { idx ->
                val active = pagerState.currentPage == idx
                Box(
                    modifier = Modifier
                        .padding(horizontal = 3.dp)
                        .height(5.dp)
                        .width(if (active) 18.dp else 6.dp)
                        .clip(CircleShape)
                        .background(if (active) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle)
                )
            }
        }
    }
}
