package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.comic.comicReadingPages
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.ComicExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun MangaPageReaderView(
    chapterId: String,
    contentVersion: Long = 0,
    pages: List<ComicPage>,
    panels: List<ComicPanel>,
    isBusy: Boolean,
    isImmersive: Boolean,
    isRightToLeft: Boolean,
    bookmarkedPages: Set<Int>,
    initialPanelIndex: Int?,
    initialPageIndex: Int,
    previousChapter: ComicChapterSummary? = null,
    nextChapter: ComicChapterSummary? = null,
    onSelectChapter: (String) -> Unit = {},
    onToggleReadingDirection: (ComicReadingDirection) -> Unit = {},
    onActivePageChanged: (Int) -> Unit,
    onToggleImmersive: () -> Unit,
    onChangePageLayout: (Int, ComicPageLayoutTemplate) -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    affectedIds: Set<String>,
    markedIds: Set<String>,
    onMark: (ComicPanel) -> Unit,
    onReviewPanel: (String) -> Unit = {},
    onRegeneratePanel: (String, String?) -> Unit = { _, _ -> },
    missingCount: Int?,
    onComposePages: () -> Unit
) {
    val panelById = remember(panels) { panels.associateBy { it.id } }

    val effectivePages = remember(pages, panels) { comicReadingPages(pages, panels) }

    if (effectivePages.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onToggleImmersive() })
                }
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "当前章节尚无分页内容",
                color = HuangguoColors.TextMuted,
                fontSize = 14.sp
            )
        }
        return
    }

    val initialPagerPage = remember(chapterId, initialPanelIndex, initialPageIndex, effectivePages, panels) {
        if (initialPanelIndex == null) {
            effectivePages.indexOfFirst { it.pageIndex == initialPageIndex }.coerceAtLeast(0)
        } else {
            val targetPanel = panels.firstOrNull { it.panelIndex == initialPanelIndex }
                ?: panels.getOrNull(initialPanelIndex)
            if (targetPanel != null) {
                effectivePages.indexOfFirst { page -> targetPanel.id in page.panelIds }
                    .takeIf { it >= 0 }
                    ?: 0
            } else {
                0
            }
        }
    }

    val pagerState = rememberPagerState(
        initialPage = initialPagerPage.coerceIn(0, effectivePages.lastIndex),
        pageCount = { effectivePages.size }
    )
    val coroutineScope = rememberCoroutineScope()

    LaunchedEffect(chapterId, initialPanelIndex, effectivePages.size) {
        if (initialPanelIndex != null) {
            val target = initialPagerPage.coerceIn(0, effectivePages.lastIndex)
            if (pagerState.currentPage != target) {
                pagerState.scrollToPage(target)
            }
        }
    }

    val safePageIdx = pagerState.currentPage.coerceIn(0, effectivePages.lastIndex)
    val currentPage = effectivePages[safePageIdx]
    val activeZoom = remember(currentPage.pageIndex, currentPage.renderedPagePath) { ComicZoomState() }
    val pageProgress = (safePageIdx + 1).toFloat() / effectivePages.size.toFloat()

    LaunchedEffect(currentPage.pageIndex) {
        onActivePageChanged(currentPage.pageIndex)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LinearProgressIndicator(
            progress = { pageProgress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
        )

        // 每页排版模板切换胶囊条（非沉浸模式下展示）
        AnimatedVisibility(visible = !isImmersive) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.ObsidianBg)
                    .padding(vertical = 7.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item(key = "layout_template_label") {
                    Text(
                        text = "排版：",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (currentPage.panelIds.size == 2 && currentPage.layoutTemplate.panelCount > 2) {
                    item(key = "fit_two_panels") {
                        WarmSelectablePill(
                            label = "消除空格 · 双格均分",
                            selected = false,
                            onClick = {
                                if (!isBusy) onChangePageLayout(currentPage.pageIndex, ComicPageLayoutTemplate.SPLIT_2)
                            }
                        )
                    }
                }
                items(ComicPageLayoutTemplate.entries, key = { it.name }) { template ->
                    WarmSelectablePill(
                        label = template.label,
                        selected = currentPage.layoutTemplate == template,
                        onClick = {
                            if (!isBusy) {
                                onChangePageLayout(currentPage.pageIndex, template)
                            }
                        }
                    )
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            reverseLayout = isRightToLeft,
            userScrollEnabled = !activeZoom.isZoomed,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { pagePos ->
            val page = effectivePages[pagePos]
            val pagePanels = remember(page, panelById) {
                page.panelIds.mapNotNull { panelById[it] }
            }
            val fallbackZoom = remember(pagePos) { ComicZoomState() }
            MangaSinglePageContent(
                page = page,
                contentVersion = contentVersion,
                rightToLeft = isRightToLeft,
                displayPageNumber = pagePos + 1,
                totalPages = effectivePages.size,
                pagePanels = pagePanels,
                isBusy = isBusy,
                previousChapter = previousChapter,
                nextChapter = nextChapter,
                onSelectChapter = onSelectChapter,
                zoom = if (pagePos == safePageIdx) activeZoom else fallbackZoom,
                onToggleImmersive = onToggleImmersive,
                onPanelPreviewClick = onPanelPreviewClick,
                onPanelEditClick = onPanelEditClick,
                affectedIds = affectedIds,
                markedIds = markedIds,
                onMark = onMark,
                onReviewPanel = onReviewPanel,
                onRegeneratePanel = onRegeneratePanel,
                missingCount = missingCount,
                onComposePages = onComposePages,
                onNavigateToPage = { target ->
                    coroutineScope.launch { pagerState.animateScrollToPage(target) }
                }
            )
        }

        // 底部翻页、书签与页码指示条（沉浸模式下自动收起）
        AnimatedVisibility(
            visible = !isImmersive,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.SurfaceCard)
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val leftIsNext = isRightToLeft
                    fun target(left: Boolean) = comicPageTarget(safePageIdx, effectivePages.size, isRightToLeft, left, activeZoom.scale)
                    val leftEnabled = target(true) != null
                    val rightEnabled = target(false) != null

                    // 左侧翻页按钮（LTR：上一页；RTL：下一页）
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (leftEnabled) HuangguoColors.SandContainer else HuangguoColors.InsetSurface)
                            .clickable(enabled = leftEnabled) {
                                target(true)?.let { page -> coroutineScope.launch { pagerState.animateScrollToPage(page) } }
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = if (leftIsNext) "下一页" else "上一页",
                            tint = if (leftEnabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (leftIsNext) "下一页" else "上一页",
                            color = if (leftEnabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    // 中间页码 + 书签 + RTL 提示
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "第 ${safePageIdx + 1} / ${effectivePages.size} 页",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(HuangguoColors.AccentSoftBg)
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                    .clickable(enabled = !isBusy) {
                                        onToggleReadingDirection(
                                            if (isRightToLeft) ComicReadingDirection.LTR else ComicReadingDirection.RTL
                                        )
                                    }
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    text = if (isRightToLeft) "右→左" else "左→右",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        if (effectivePages.size <= 12) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                effectivePages.indices.forEach { idx ->
                                    val dotBookmarked = effectivePages[idx].pageIndex in bookmarkedPages
                                    Box(
                                        modifier = Modifier
                                            .size(if (idx == safePageIdx) 7.dp else 5.dp)
                                            .clip(CircleShape)
                                            .background(
                                                when {
                                                    idx == safePageIdx -> HuangguoColors.MangoGold
                                                    dotBookmarked -> HuangguoColors.MangoAmber
                                                    else -> HuangguoColors.SandHigh
                                                }
                                            )
                                    )
                                }
                            }
                        }
                    }

                    // 右侧翻页按钮（LTR：下一页；RTL：上一页）
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (rightEnabled) HuangguoColors.SandContainer else HuangguoColors.InsetSurface)
                            .clickable(enabled = rightEnabled) {
                                target(false)?.let { page -> coroutineScope.launch { pagerState.animateScrollToPage(page) } }
                            }
                            .padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (leftIsNext) "上一页" else "下一页",
                            color = if (rightEnabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = if (leftIsNext) "上一页" else "下一页",
                            tint = if (rightEnabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}
@Composable
private fun MangaSinglePageContent(
    page: ComicPage,
    contentVersion: Long,
    rightToLeft: Boolean,
    displayPageNumber: Int,
    totalPages: Int,
    pagePanels: List<ComicPanel>,
    isBusy: Boolean,
    previousChapter: ComicChapterSummary? = null,
    nextChapter: ComicChapterSummary? = null,
    onSelectChapter: (String) -> Unit = {},
    zoom: ComicZoomState,
    onToggleImmersive: () -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    affectedIds: Set<String>,
    markedIds: Set<String>,
    onMark: (ComicPanel) -> Unit,
    onReviewPanel: (String) -> Unit = {},
    onRegeneratePanel: (String, String?) -> Unit = { _, _ -> },
    missingCount: Int?,
    onComposePages: () -> Unit,
    onNavigateToPage: (Int) -> Unit
) {
    val context = LocalContext.current
    val renderedPagePath = page.renderedPagePath
    val renderKey = "${renderedPagePath}_v$contentVersion"
    var readable by remember(renderKey) { mutableStateOf(false) }
    LaunchedEffect(renderKey) {
        readable = renderedPagePath.isNotBlank() && withContext(Dispatchers.IO) {
            ComicExporter.isDecodableImage(File(renderedPagePath))
        }
    }
    val zoomScale = zoom.scale

    fun navigate(leftButton: Boolean) {
        val target = comicPageTarget(
            index = displayPageNumber - 1,
            count = totalPages,
            rightToLeft = rightToLeft,
            leftButton = leftButton,
            scale = zoom.scale
        ) ?: return
        onNavigateToPage(target)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .comicZoomGestures(
                state = zoom,
                onTap = { offset ->
                    handleComicReaderTap(
                        x = offset.x,
                        width = zoom.viewportSize.width.toFloat(),
                        onLeftEdge = { navigate(leftButton = true) },
                        onRightEdge = { navigate(leftButton = false) },
                        onCenter = onToggleImmersive
                    )
                }
            )
            .graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.pan.x
                translationY = zoom.pan.y
            }
            .verticalScroll(rememberScrollState(), enabled = !zoom.isZoomed)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (readable) {
            // 已合成页漫整页图（支持双指缩放 1f..3f 与双击 2f <-> 1f 切换）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(HuangguoColors.SurfaceCard)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                    .padding(6.dp)
            ) {
                ComicAsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(resolveComicImageModel(renderedPagePath))
                        .memoryCacheKey(renderKey)
                        .crossfade(true)
                        .build(),
                    contentDescription = "第${displayPageNumber}页漫画",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                )

                if (zoom.isZoomed) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.TextPrimary.copy(alpha = 0.72f))
                            .clickable { zoom.reset() }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = String.format(Locale.US, "%.1fx · 重置", zoomScale),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            if (pagePanels.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(pagePanels, key = { it.id }) { panel ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(999.dp))
                                .clickable {
                                    if (panel.imagePath.isNotBlank()) {
                                        onPanelPreviewClick(panel)
                                    } else {
                                        onPanelEditClick(panel)
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "第 ${panel.panelIndex + 1} 格（${panel.bubbles.size} 气泡）" + if (panel.id in affectedIds) " · 分镜差异" else "",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            )
                            RepairMarkButton(panel.id in markedIds) { onMark(panel) }
                            Text(
                                text = "质检",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clickable(enabled = !isBusy) { onReviewPanel(panel.id) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                            Text(
                                text = "重绘",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clickable(enabled = !isBusy) { onRegeneratePanel(panel.id, null) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        } else {
            // 未合成页漫：网格预览各分格 + 「合成页漫」按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(HuangguoColors.SandContainer)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "第 $displayPageNumber 页尚未合成排版",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = when {
                            missingCount == null -> "正在检查全话分格…"
                            missingCount > 0 -> "全话还有 $missingCount 格待绘制或质检，就绪后可本地合成。"
                            else -> "使用现有分格合成全话，不会重新生图。"
                        },
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp
                    )
                }
                Button(
                    onClick = onComposePages,
                    enabled = !isBusy && missingCount == 0,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "合成页漫",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            val borderless = page.borderless
            val bleedOut = page.bleedOut
            val outerMargin = if (borderless || bleedOut) 0f else 36f * page.marginScale.coerceIn(0f, 2.5f)
            val gutter = if (borderless) 0f else 20f * page.gutterScale.coerceIn(0f, 2.5f)
            val rects = ComicLayoutEngine.computePagePanelRects(
                template = page.layoutTemplate,
                pageWidth = 1080f,
                pageHeight = 1500f,
                outerMargin = outerMargin,
                gutter = gutter,
                rightToLeft = rightToLeft,
                customPanelWeights = page.customPanelWeights
            )
            val single = page.layoutTemplate == ComicPageLayoutTemplate.FULL_PAGE
            val frameBorderless = single || borderless || bleedOut
            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(0.72f)) {
                val pageWidthPx = constraints.maxWidth.toFloat()
                pagePanels.take(rects.size).zip(rects).forEach { (panel, rect) ->
                    val cellLeftPx = pageWidthPx * (rect.left / 1080f)
                    MangaGridPreviewCell(
                        panel = panel,
                        zoom = zoom,
                        borderless = frameBorderless, fit = single,
                        onImageTap = { offset ->
                            handleComicReaderTap(
                                x = cellLeftPx + offset.x,
                                width = pageWidthPx,
                                onLeftEdge = { navigate(leftButton = true) },
                                onRightEdge = { navigate(leftButton = false) },
                                onCenter = {
                                    if (panel.imagePath.isNotBlank()) {
                                        onPanelPreviewClick(panel)
                                    } else {
                                        onPanelEditClick(panel)
                                    }
                                }
                            )
                        },
                        onEditClick = { onPanelEditClick(panel) },
                        affected = panel.id in affectedIds, marked = panel.id in markedIds, onMark = { onMark(panel) },
                        modifier = Modifier.offset(maxWidth * (rect.left / 1080f), maxHeight * (rect.top / 1500f))
                            .size(maxWidth * (rect.width / 1080f), maxHeight * (rect.height / 1500f))
                    )
                }
            }
            val overflowPanels = pagePanels.drop(rects.size)
            if (overflowPanels.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(if (frameBorderless) 0.dp else 8.dp)
                ) {
                    overflowPanels.forEach { panel ->
                        MangaGridPreviewCell(
                            panel = panel,
                            zoom = zoom,
                            borderless = frameBorderless,
                            onImageTap = { offset ->
                                handleComicReaderTap(
                                    x = offset.x,
                                    width = zoom.viewportSize.width.toFloat(),
                                    onLeftEdge = { navigate(leftButton = true) },
                                    onRightEdge = { navigate(leftButton = false) },
                                    onCenter = {
                                        if (panel.imagePath.isNotBlank()) {
                                            onPanelPreviewClick(panel)
                                        } else {
                                            onPanelEditClick(panel)
                                        }
                                    }
                                )
                            },
                            onEditClick = { onPanelEditClick(panel) },
                            affected = panel.id in affectedIds, marked = panel.id in markedIds, onMark = { onMark(panel) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(180.dp)
                        )
                    }
                }
            }
        }
        if ((displayPageNumber == totalPages || displayPageNumber == 1) && (previousChapter != null || nextChapter != null)) {
            ChapterNavigationFooterBar(
                previousChapter = if (displayPageNumber == 1 || totalPages == 1) previousChapter else null,
                nextChapter = if (displayPageNumber == totalPages) nextChapter else null,
                onSelectChapter = onSelectChapter
            )
        }
    }
}
@Composable
private fun MangaGridPreviewCell(
    panel: ComicPanel,
    zoom: ComicZoomState,
    onImageTap: (Offset) -> Unit,
    onEditClick: () -> Unit,
    affected: Boolean,
    marked: Boolean,
    onMark: () -> Unit,
    modifier: Modifier = Modifier,
    borderless: Boolean = false,
    fit: Boolean = false
) {
    val context = LocalContext.current
    val imagePath = panel.imagePath

    Column(
        modifier = modifier
            .then(
                if (borderless) {
                    Modifier
                } else {
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                }
            )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .then(if (borderless) Modifier else Modifier.background(HuangguoColors.InsetSurface))
                .comicZoomTapGestures(state = zoom) { offset -> onImageTap(offset) },
            contentAlignment = Alignment.Center
        ) {
            if (imagePath.isNotBlank()) {
                ComicAsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(resolveComicImageModel(imagePath))
                        .memoryCacheKey("${panel.id}_grid_r${panel.revision}_$imagePath")
                        .crossfade(true)
                        .build(),
                    contentDescription = "第${panel.panelIndex + 1}格预览",
                    contentScale = if (fit) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = panel.visualPrompt.ifBlank { "待绘制分格" },
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(10.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.TextPrimary.copy(alpha = 0.72f))
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "#${panel.panelIndex + 1}" + if (affected) " · 分镜差异" else "",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            PanelQualityBadge(
                panel = panel,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEditClick)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "${panel.bubbles.size} 气泡",
                modifier = Modifier.weight(1f), maxLines = 1,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
            RepairMarkButton(marked, onMark)
            Text(
                text = "编辑",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
