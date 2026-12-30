package com.huangguo.drama.ui.comic

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPageRenderStyle
import com.huangguo.drama.comic.ComicPageRenderer
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.comic.ComicTypographyConfig
import com.huangguo.drama.comic.withComicCancellation
import com.huangguo.drama.ui.theme.HuangguoColors
import com.huangguo.drama.comic.needsVisionReview
import java.io.File

@Composable
internal fun WebtoonStripReaderView(
    chapterId: String,
    panels: List<ComicPanel>,
    missingCount: Int,
    isBusy: Boolean,
    initialPanelIndex: Int?,
    initialPageIndex: Int,
    initialOffsetPx: Int,
    affectedIds: Set<String>,
    markedIds: Set<String>,
    onMark: (ComicPanel) -> Unit,
    bookmarkedPages: Set<Int> = emptySet(),
    previousChapter: ComicChapterSummary? = null,
    nextChapter: ComicChapterSummary? = null,
    onSelectChapter: (String) -> Unit = {},
    onActivePageChanged: (Int, Int) -> Unit,
    onToggleImmersive: () -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    onReviewPanel: (String) -> Unit,
    onRenderMissingPanels: () -> Unit,
    onRegeneratePanel: (String, String?) -> Unit,
    hookEnding: String = "",
    gutterScale: Float = 1f,
    seamlessPreview: Boolean? = null,
    artStyle: ComicArtStyle? = null,
    chapterPostProcess: ComicTonePostProcess? = null,
    fullPagePanelIds: Set<String> = emptySet(),
    typography: ComicTypographyConfig? = null,
    postProcessPreviewEnabled: Boolean = true
) {
    if (panels.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onToggleImmersive() })
                }
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "当前章节尚无漫画分格",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "请先从小说章节生成漫画分镜脚本与分格画面。",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    val bannerOffset = if (missingCount > 0) 1 else 0
    val orderedPanels = remember(panels) { panels.sortedBy { it.panelIndex } }
    val indexById = remember(orderedPanels) { orderedPanels.associate { it.id to it.panelIndex } }
    val firstIndex = remember(chapterId, orderedPanels, initialPanelIndex, initialPageIndex) {
        val target = initialPanelIndex ?: initialPageIndex
        orderedPanels.indexOfFirst { it.panelIndex == target }.takeIf { it >= 0 }
            ?: orderedPanels.indexOfLast { it.panelIndex <= target }.coerceAtLeast(0)
    }
    // Anchor the list to a real panel, never to the asynchronous missing-art banner.
    val initialOffset = if (initialPanelIndex == null && orderedPanels[firstIndex].panelIndex == initialPageIndex) {
        initialOffsetPx.coerceAtLeast(0)
    } else 0
    val listState = rememberLazyListState(firstIndex + bannerOffset, initialOffset)
    val zoom = remember(chapterId) { ComicZoomState() }
    val scope = rememberCoroutineScope()
    var internalSeamless by rememberSaveable(chapterId) { mutableStateOf(false) }
    var gutterScaleOverride by remember(chapterId, gutterScale) { mutableFloatStateOf(gutterScale.coerceIn(0f, 3f)) }
    var showGutterControls by remember(chapterId) { mutableStateOf(false) }
    val effectiveSeamless = seamlessPreview ?: internalSeamless
    val effectiveGutterScale = gutterScaleOverride
    val reportProgress by androidx.compose.runtime.rememberUpdatedState(onActivePageChanged)
    LaunchedEffect(chapterId, initialPanelIndex) {
        if (initialPanelIndex != null) listState.scrollToItem(firstIndex + bannerOffset)
    }

    val rawVisiblePanelIdx by remember(bannerOffset) {
        derivedStateOf { listState.firstVisibleItemIndex - bannerOffset }
    }
    val readingProgress by remember(orderedPanels.size, bannerOffset) {
        derivedStateOf {
            if (rawVisiblePanelIdx < 0 || orderedPanels.isEmpty()) {
                0f
            } else {
                (rawVisiblePanelIdx.coerceAtMost(orderedPanels.lastIndex) + 1)
                    .toFloat() / orderedPanels.size.toFloat()
            }
        }
    }

    LaunchedEffect(chapterId, orderedPanels, bannerOffset) {
        snapshotFlow {
            val info = listState.layoutInfo
            // The list may still report the previous layout on the frame a banner appears.
            val first = info.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
            when (val key = first?.key) {
                null -> null
                "missing_panels_banner" -> orderedPanels.firstOrNull()?.let { it.panelIndex to 0 }
                is String -> indexById[key]?.let { it to listState.firstVisibleItemScrollOffset }
                else -> null
            }
        }.distinctUntilChanged().collect { position ->
            if (position != null) reportProgress(position.first, position.second)
        }
    }

    // 左右 18% 边缘翻页：上一格可回到顶部 Banner（原始索引 -1）
    fun navigateByPanel(leftEdge: Boolean) {
        if (zoom.isZoomed) return
        val current = listState.firstVisibleItemIndex - bannerOffset
        val target = current + if (leftEdge) -1 else 1
        val minPanel = if (bannerOffset > 0) -1 else 0
        if (target < minPanel || target > orderedPanels.lastIndex) return
        scope.launch { listState.animateScrollToItem(target + bannerOffset) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .comicZoomGestures(
                state = zoom,
                onVerticalPan = { delta ->
                    delta + listState.dispatchRawDelta(-delta / zoom.scale) * zoom.scale
                },
                onTap = { offset ->
                    handleComicReaderTap(
                        x = offset.x,
                        width = zoom.viewportSize.width.toFloat(),
                        onLeftEdge = { navigateByPanel(leftEdge = true) },
                        onRightEdge = { navigateByPanel(leftEdge = false) },
                        onCenter = onToggleImmersive
                    )
                }
            )
    ) {
        LinearProgressIndicator(
            progress = { readingProgress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
        )

        if (zoom.isZoomed) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    text = "重置缩放",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    modifier = Modifier.clickable { zoom.reset() }.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }

        // 轻量阅读预览控制条：无缝紧贴切换 + 格间距滑块（rememberSaveable 记忆无缝开关）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (effectiveSeamless) "无缝紧贴：开" else "无缝紧贴：关",
                color = if (effectiveSeamless) Color.White else HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (effectiveSeamless) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                    .clickable { internalSeamless = !internalSeamless }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                text = "格间距 ${String.format(java.util.Locale.US, "%.1fx", effectiveGutterScale)}",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SandContainer)
                    .clickable { showGutterControls = !showGutterControls }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            )
        }
        if (showGutterControls) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Slider(
                    value = effectiveGutterScale,
                    onValueChange = { gutterScaleOverride = it.coerceIn(0f, 3f) },
                    valueRange = 0f..3f,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "重置",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    modifier = Modifier.clickable { gutterScaleOverride = 1f }.padding(6.dp)
                )
            }
        }

        LazyColumn(
            state = listState,
            userScrollEnabled = !zoom.isZoomed,
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.pan.x
                    translationY = zoom.pan.y
                },
            contentPadding = if (effectiveSeamless) PaddingValues(0.dp) else PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            if (missingCount > 0) {
                item(key = "missing_panels_banner") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.WarningSoftBg)
                            .border(1.dp, HuangguoColors.DecisionStroke, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "还有 $missingCount 格待绘制或质检",
                                color = HuangguoColors.WarningInk,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "点击一键补全未出图分格，或轻点任意分格查看大图与编辑气泡。",
                                color = HuangguoColors.TextSecondary,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        }
                        Button(
                            onClick = onRenderMissingPanels,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = HuangguoColors.MangoGold,
                                contentColor = Color.White
                            ),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = "一键生图",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                }
            }

            itemsIndexed(orderedPanels, key = { _, p -> p.id }) { idx, panel ->
                if (idx == 0) {
                    val topGutterBubbles = panel.bubbles.filter {
                        it.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_ABOVE && it.text.isNotBlank()
                    }
                    if (topGutterBubbles.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            topGutterBubbles.forEach { gb ->
                                Text(gb.text, color = HuangguoColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
                WebtoonPanelCard(
                    panel = panel,
                    isBusy = isBusy,
                    isBookmarked = panel.panelIndex in bookmarkedPages,
                    affected = panel.id in affectedIds, marked = panel.id in markedIds,
                    onMark = { onMark(panel) },
                    zoom = zoom,
                    onImageClick = {
                        if (panel.imagePath.isNotBlank()) {
                            onPanelPreviewClick(panel)
                        } else {
                            onPanelEditClick(panel)
                        }
                    },
                    onLeftEdgeClick = { navigateByPanel(leftEdge = true) },
                    onRightEdgeClick = { navigateByPanel(leftEdge = false) },
                    onEditClick = { onPanelEditClick(panel) },
                    onReview = { onReviewPanel(panel.id) },
                    onRenderMissingPanels = onRenderMissingPanels,
                    onRegenerateSingle = { onRegeneratePanel(panel.id, null) },
                    onRepairWithSuggestion = { repairPrompt ->
                        onRegeneratePanel(panel.id, repairPrompt)
                    },
                    seamless = effectiveSeamless,
                    artStyle = artStyle,
                    chapterPostProcess = chapterPostProcess,
                    fullPage = panel.id in fullPagePanelIds,
                    postProcessPreviewEnabled = postProcessPreviewEnabled,
                    typography = typography
                )
                if (idx < orderedPanels.lastIndex) {
                    val nextPanel = orderedPanels[idx + 1]
                    val gutterBubbles = buildList {
                        addAll(panel.bubbles.filter { it.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_BELOW && it.text.isNotBlank() })
                        addAll(nextPanel.bubbles.filter { it.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_ABOVE && it.text.isNotBlank() })
                    }
                    val transition = if (effectiveSeamless) null else panel.gutterTransition
                    val baseGapDp = if (effectiveSeamless) {
                        0f
                    } else {
                        (if (transition != null && transition != com.huangguo.drama.domain.model.WebtoonGutterTransition.DEFAULT) {
                            (20f * transition.heightMultiplier * panel.gutterHeightMultiplier.coerceIn(0.3f, 4f)).coerceIn(8f, 180f)
                        } else {
                            (12f * panel.gutterHeightMultiplier.coerceIn(0.3f, 4f)).coerceIn(4f, 120f)
                        } * effectiveGutterScale).coerceIn(0f, 480f)
                    }
                    val hasSpecialBand = !effectiveSeamless && transition != null && transition != com.huangguo.drama.domain.model.WebtoonGutterTransition.DEFAULT
                    if (hasSpecialBand || gutterBubbles.isNotEmpty()) {
                        val bandMod = if (hasSpecialBand) {
                            Modifier.background(
                                Brush.verticalGradient(
                                    listOf(Color(transition!!.topColorHex), Color(transition.bottomColorHex))
                                )
                            )
                        } else Modifier
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (gutterBubbles.isEmpty()) Modifier.height(baseGapDp.dp) else Modifier.heightIn(min = baseGapDp.dp).padding(vertical = 8.dp))
                                .then(bandMod),
                            contentAlignment = Alignment.Center
                        ) {
                            if (gutterBubbles.isNotEmpty()) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val inkColor = if (hasSpecialBand && transition!!.isDarkOrMist) Color(0xFFF3F4F6) else HuangguoColors.TextPrimary
                                    gutterBubbles.forEach { gb ->
                                        Text(
                                            text = gb.text,
                                            color = inkColor,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            }
                        }
                    } else if (baseGapDp > 0f) {
                        Spacer(modifier = Modifier.height(baseGapDp.dp))
                    }
                } else {
                    val tailGutterBubbles = panel.bubbles.filter {
                        it.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_BELOW && it.text.isNotBlank()
                    }
                    if (tailGutterBubbles.isNotEmpty()) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            tailGutterBubbles.forEach { gb ->
                                Text(gb.text, color = HuangguoColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }

            if (hookEnding.isNotBlank()) {
                item(key = "webtoon_hook_ending") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("下话悬念钩子", color = HuangguoColors.MangoGold, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            Text(hookEnding.trim(), color = HuangguoColors.TextSecondary, fontSize = 12.5.sp, lineHeight = 18.sp)
                        }
                    }
                }
            }

            if (previousChapter != null || nextChapter != null) {
                item(key = "webtoon_chapter_nav") {
                    ChapterNavigationFooterBar(
                        previousChapter = previousChapter,
                        nextChapter = nextChapter,
                        onSelectChapter = onSelectChapter
                    )
                }
            }

            item(key = "webtoon_bottom_spacer") {
                Spacer(modifier = Modifier.navigationBarsPadding().height(12.dp))
            }
        }
    }
}
@Composable
private fun WebtoonPanelCard(
    panel: ComicPanel,
    isBusy: Boolean,
    isBookmarked: Boolean,
    affected: Boolean,
    marked: Boolean,
    onMark: () -> Unit,
    zoom: ComicZoomState,
    onImageClick: () -> Unit,
    onLeftEdgeClick: () -> Unit,
    onRightEdgeClick: () -> Unit,
    onEditClick: () -> Unit,
    onReview: () -> Unit,
    onRenderMissingPanels: () -> Unit,
    onRegenerateSingle: () -> Unit,
    onRepairWithSuggestion: (String) -> Unit = {},
    seamless: Boolean = false,
    artStyle: ComicArtStyle? = null,
    chapterPostProcess: ComicTonePostProcess? = null,
    fullPage: Boolean = false,
    postProcessPreviewEnabled: Boolean = true,
    typography: ComicTypographyConfig? = null
) {
    val context = LocalContext.current
    val imagePath = panel.imagePath
    var imageWidthPx by remember { mutableFloatStateOf(0f) }
    val aspectRatio = remember(panel.aspect) {
        val w = panel.aspect.widthRatio.coerceAtLeast(1f)
        val h = panel.aspect.heightRatio.coerceAtLeast(1f)
        (w / h).coerceIn(0.45f, 2.2f)
    }
    val resolvedPost = remember(panel, chapterPostProcess) { panel.resolvedPostProcess(chapterPostProcess) }
    val resolvedEffects = remember(panel, artStyle, fullPage) { panel.resolvedEffects(artStyle, fullPage) }
    val needPostProcessPreview = postProcessPreviewEnabled &&
        (resolvedPost != null || resolvedEffects.speedLines || resolvedEffects.focusLines || resolvedEffects.screentone)
    val localPreviewPath = remember(imagePath) {
        imagePath.trim().takeIf { p ->
            p.isNotBlank() &&
                !p.startsWith("http://", ignoreCase = true) &&
                !p.startsWith("https://", ignoreCase = true) &&
                !p.startsWith("content://", ignoreCase = true)
        }?.removePrefix("file://")
    }
    val previewWidthPx = 720
    val renderStyle = remember(typography) { ComicPageRenderStyle.fromTypography(typography) }
    val previewBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        panel.id, panel.imagePath, panel.revision, resolvedPost, resolvedEffects, artStyle, fullPage,
        needPostProcessPreview, localPreviewPath, previewWidthPx, renderStyle
    ) {
        if (!needPostProcessPreview || localPreviewPath == null) {
            value = null
            return@produceState
        }
        val post = resolvedPost
        val effects = resolvedEffects
        val lastMod = withContext(Dispatchers.IO) { File(localPreviewPath).lastModified() }
        value = WebtoonPostProcessPreviewCache.getOrRender(
            key = buildString {
                append(panel.id).append('|').append(panel.revision).append('|').append(localPreviewPath)
                append('|').append(lastMod)
                append('|').append(post).append('|').append(effects)
                append('|').append(artStyle).append('|').append(fullPage)
                append('|').append(renderStyle)
            }
        ) {
            renderWebtoonPanelPreviewBitmap(
                imagePath = localPreviewPath,
                panel = panel.copy(effects = effects, bubbles = emptyList()),
                targetWidth = previewWidthPx,
                postProcess = post,
                artStyle = artStyle,
                style = renderStyle,
                fullPage = fullPage
            )
        }
    }

    val cardShape = if (seamless) RoundedCornerShape(0.dp) else RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (seamless) Modifier else Modifier.clip(cardShape))
            .background(HuangguoColors.SurfaceCard)
            .then(if (seamless) Modifier else Modifier.border(1.dp, HuangguoColors.BorderSubtle, cardShape))
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .background(HuangguoColors.InsetSurface)
                .onSizeChanged { imageWidthPx = it.width.toFloat() }
                .comicZoomTapGestures(state = zoom) { offset ->
                    handleComicReaderTap(
                        x = offset.x,
                        width = imageWidthPx,
                        onLeftEdge = onLeftEdgeClick,
                        onRightEdge = onRightEdgeClick,
                        onCenter = onImageClick
                    )
                }
        ) {
            val containerWidth = maxWidth
            val containerHeight = maxHeight

            if (imagePath.isNotBlank()) {
                val renderedPreview = previewBitmap
                if (renderedPreview != null) {
                    Image(
                        bitmap = renderedPreview,
                        contentDescription = "第${panel.panelIndex + 1}格漫画",
                        contentScale = if (fullPage || panel.preservesOriginal) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val model = remember(imagePath, panel.revision) {
                        resolveComicImageModel(imagePath)
                    }
                    ComicAsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(model)
                            .memoryCacheKey("${panel.id}_r${panel.revision}_$imagePath")
                            .crossfade(true)
                            .build(),
                        contentDescription = "第${panel.panelIndex + 1}格漫画",
                        contentScale = if (fullPage || panel.preservesOriginal) ContentScale.Fit else ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                WarmPaperPanelPlaceholder(
                    panel = panel,
                    isBusy = isBusy,
                    onRenderAll = onRenderMissingPanels,
                    onRenderSingle = onRegenerateSingle
                )
            }

            // 后处理实时预览角标
            if (previewBitmap != null && needPostProcessPreview) {
                Text(
                    text = "后处理预览",
                    color = Color.White,
                    fontSize = 10.sp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 8.dp, top = 36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color.Black.copy(alpha = 0.55f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }

            // 实时轻量气泡预览叠层（0 费用即时反映气泡修改；留白带气泡改绘于格间过渡带内）
            panel.bubbles.forEach { bubble ->
                val inGutterBand = bubble.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_ABOVE ||
                    bubble.placementZone == com.huangguo.drama.comic.ComicBubblePlacementZone.GUTTER_BELOW
                if (!inGutterBand && bubble.text.isNotBlank()) {
                    BubblePreviewOverlay(
                        bubble = bubble,
                        containerWidth = containerWidth,
                        containerHeight = containerHeight
                    )
                }
            }

            // 左上角格号与状态浮标
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.TextPrimary.copy(alpha = 0.68f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "#${panel.panelIndex + 1}" + if (affected) " · 分镜差异" else "",
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
                if (isBookmarked) {
                    Text(text = "书签", color = HuangguoColors.MangoGold, fontSize = 10.5.sp)
                }
                if (panel.status == ComicPanelStatus.RENDERING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = Color.White
                    )
                }
            }

            // 右上角 AI 画质状态浮标
            PanelQualityBadge(
                panel = panel,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
            )
        }

        // Review outages should never turn the recovery action into another paid drawing.
        val repairSuggestion = remember(panel) { ComicGenerationPipeline.suggestedRepairPromptFor(panel) }
        val reviewOnly = panel.needsVisionReview() && !panel.needsRedraw && panel.status == ComicPanelStatus.READY
        val showQualityWarning = panel.qualityStatus == ComicQualityStatus.VISION_FAILED ||
            reviewOnly ||
            (panel.failureReason.isNotBlank() && panel.qualityStatus != ComicQualityStatus.VISION_PASSED)
        if (showQualityWarning) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(HuangguoColors.WarningSoftBg)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (reviewOnly) "底图已保留，待视觉补检" else panel.failureReason.ifBlank {
                        panel.recheckResult?.summary.orEmpty()
                    }.ifBlank { "质检未通过，建议按 AI 修复意见重绘" },
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (!isBusy) HuangguoColors.MangoGold else HuangguoColors.SandContainer)
                        .clickable(enabled = !isBusy) {
                            if (reviewOnly) {
                                onReview()
                            } else if (repairSuggestion != null) {
                                onRepairWithSuggestion(repairSuggestion)
                            } else {
                                onRegenerateSingle()
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (reviewOnly) "仅补检此格" else if (repairSuggestion != null) "按建议重绘" else "重新绘制",
                        color = if (!isBusy) Color.White else HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        if (!seamless) {
        // 底部轻信息条（镜头 / 气泡数量 / 点击编辑提示）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onEditClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val metaText = buildList {
                if (panel.sceneName.isNotBlank()) add(panel.sceneName)
                if (panel.cameraAngle.isNotBlank()) add(panel.cameraAngle)
                add(panel.aspect.ratioLabel)
            }.joinToString(" · ")

            Text(
                text = metaText.ifBlank { "第 ${panel.panelIndex + 1} 格" },
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            RepairMarkButton(marked, onMark)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.SandContainer)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "编辑气泡",
                    tint = HuangguoColors.TextPrimary,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = if (panel.bubbles.isEmpty()) "加气泡" else "${panel.bubbles.size} 气泡",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        }
    }
}

/**
 * 阅读器后处理预览有界缓存 + 串行渲染互斥锁：
 * - 最多保留 8 张预览图引用（约 25MB 上限），超出后从 LRU 移除引用交由 GC 回收；
 *   不主动 recycle 仍可能被 Compose 当前帧引用的 Bitmap，避免绘制时报 recycled bitmap 崩溃。
 * - 全局 Mutex 保证同一时刻只做 1 张后处理合成，避免并发解码大图峰值内存叠加。
 */
private object WebtoonPostProcessPreviewCache {
    private const val MAX_ENTRIES = 8
    private val lock = Any()
    private val mutex = Mutex()
    private val cache = object : LinkedHashMap<String, ImageBitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean {
            return size > MAX_ENTRIES
        }
    }

    suspend fun getOrRender(key: String, render: suspend () -> Bitmap?): ImageBitmap? {
        synchronized(lock) { cache[key]?.let { return it } }
        return mutex.withLock {
            synchronized(lock) { cache[key]?.let { return@withLock it } }
            val bitmap = render() ?: return@withLock null
            if (bitmap.isRecycled) return@withLock null
            val imageBitmap = bitmap.asImageBitmap()
            synchronized(lock) {
                cache.put(key, imageBitmap)
            }
            imageBitmap
        }
    }
}

/**
 * 复用导出渲染器 [com.huangguo.drama.comic.ComicPageRenderer.renderPanelWithBubbles] 的渲染管线：
 * 内部包含 `resolvedPostProcess`（`ComicToneProcessor.applyInPlace`：灰阶/点缀色/对比度/黑白场/暗角/底端渐暗/颗粒/暖光 Bloom）
 * 以及漫画特效（`effects`：速度线 / 集中线 / 网点纸）、遮挡层与矢量边框；上层再叠 BubblePreviewOverlay 保持气泡实时交互。
 */
private suspend fun renderWebtoonPanelPreviewBitmap(
    imagePath: String,
    panel: ComicPanel,
    targetWidth: Int,
    postProcess: ComicTonePostProcess?,
    artStyle: ComicArtStyle?,
    style: ComicPageRenderStyle,
    fullPage: Boolean
): Bitmap? = withContext(Dispatchers.Default) {
    val file = File(imagePath)
    if (!file.isFile || !file.canRead()) return@withContext null
    withComicCancellation {
        runCatching {
            ComicPageRenderer().renderPanelWithBubbles(
                panel = panel.copy(imagePath = file.absolutePath),
                targetWidth = targetWidth,
                monochrome = artStyle?.isMonochrome == true,
                artStyle = artStyle,
                verticalText = false,
                style = style,
                fullPage = fullPage,
                chapterPostProcess = postProcess
            )
        }.getOrNull()
    }
}

@Composable
private fun WarmPaperPanelPlaceholder(
    panel: ComicPanel,
    isBusy: Boolean,
    onRenderAll: () -> Unit,
    onRenderSingle: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HuangguoColors.InsetSurface)
            .padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val (badgeBg, badgeInk, badgeText) = when {
            panel.needsRedraw && panel.status == ComicPanelStatus.READY ->
                Triple(HuangguoColors.WarningSoftBg, HuangguoColors.MangoGold, "提示词已改·待重绘")
            panel.status == ComicPanelStatus.PENDING -> Triple(HuangguoColors.SandContainer, HuangguoColors.TextSecondary, "待生成")
            panel.status == ComicPanelStatus.RENDERING -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "正在绘制…")
            panel.status == ComicPanelStatus.READY -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已就绪")
            else -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "生成失败")
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(badgeBg)
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) {
            Text(
                text = "第 ${panel.panelIndex + 1} 格 · $badgeText",
                color = badgeInk,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
        }

        if (panel.visualPrompt.isNotBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = panel.visualPrompt,
                color = HuangguoColors.TextSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }

        if (panel.status == ComicPanelStatus.FAILED && panel.errorMessage.isNotBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = HuangguoColors.ErrorInk,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = panel.errorMessage,
                    color = HuangguoColors.ErrorInk,
                    fontSize = 11.5.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onRenderAll,
                enabled = !isBusy && panel.status != ComicPanelStatus.RENDERING,
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "一键生图",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            OutlinedButton(
                onClick = onRenderSingle,
                enabled = !isBusy && panel.status != ComicPanelStatus.RENDERING,
                shape = RoundedCornerShape(999.dp),
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "仅画此格",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
