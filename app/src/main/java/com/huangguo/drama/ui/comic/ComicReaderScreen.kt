package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicPage
import com.huangguo.drama.comic.ComicPageLayoutTemplate
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.ComicExporter
import com.huangguo.drama.comic.isUsable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private const val ZOOM_THRESHOLD = 1.05f

internal fun comicPageTarget(index: Int, count: Int, rightToLeft: Boolean, leftButton: Boolean, scale: Float): Int? {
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
    onConvertToMotionComic: () -> Unit = {},
    onCancelBusy: () -> Unit = {},
    onChangePageLayout: (pageIndex: Int, template: ComicPageLayoutTemplate) -> Unit = { _, _ -> },
    onMovePanelUp: (panelId: String) -> Unit = {},
    onMovePanelDown: (panelId: String) -> Unit = {},
    onDeletePanel: (panelId: String) -> Unit = {},
    onReplacePanelImage: ((panelId: String) -> Unit)? = null,
    onSharePanel: (panelId: String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var editingPanelId by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf<String?>(null) }
    var viewingPanelId by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf<String?>(null) }
    var isImmersive by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf(false) }
    var activePageIndex by remember(chapter.projectId, chapter.id, chapter.format) { mutableIntStateOf(chapter.lastReadPageIndex) }
    val restoredPanelIndex = remember(chapter.projectId, chapter.id, chapter.format, initialPanelIndex) {
        initialPanelIndex ?: chapter.panels.firstOrNull { it.pageIndex == chapter.lastReadPageIndex }?.panelIndex
    }
    fun showPage(index: Int) {
        if (activePageIndex != index) {
            activePageIndex = index
            onReadingProgress(chapter.id, index)
        }
    }
    var showExportMenu by remember { mutableStateOf(false) }
    var showRenameDialog by remember(chapter.projectId, chapter.id, chapter.format) { mutableStateOf(false) }
    var showDeleteChapterConfirm by remember(chapter.projectId, chapter.id, chapter.createdAtMs, chapter.contentVersion) { mutableStateOf(false) }

    var measuredReady by remember(chapter.projectId, chapter.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(chapter.projectId, chapter.id, chapter.panels) {
        measuredReady = withContext(Dispatchers.IO) { chapter.panels.count { it.isUsable() } }
    }
    val readyCount = measuredReady?.coerceAtMost(chapter.panels.size)
    val missingCount = chapter.panels.size - (readyCount ?: chapter.panels.size)
    val editingPanelIndex = remember(chapter.panels, editingPanelId) {
        editingPanelId?.let { targetId -> chapter.panels.indexOfFirst { it.id == targetId } } ?: -1
    }
    val editingPanel = remember(chapter.panels, editingPanelIndex) {
        chapter.panels.getOrNull(editingPanelIndex)
    }
    val viewingPanel = remember(chapter.panels, viewingPanelId) {
        viewingPanelId?.let { targetId -> chapter.panels.firstOrNull { it.id == targetId } }
    }
    val isCurrentPageBookmarked = activePageIndex in bookmarkedPages

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
            AnimatedVisibility(
                visible = !isImmersive,
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.ObsidianBg)
                        .statusBarsPadding()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // 左侧：暖沙「← 返回」胶囊
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable(onClick = onBack)
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = HuangguoColors.TextPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "返回",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        // 中间：章节标题与画风标签
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = "第${chapter.chapterNumber}话 · ${chapter.title.ifBlank { "未命名漫画" }}",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = chapter.artStyle.label,
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                                Text(
                                    text = if (readyCount == null) "检查分格中" else "$readyCount/${chapter.panels.size} 格就绪",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1
                                )
                            }
                        }

                        // 书签切换按钮
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(
                                    if (isCurrentPageBookmarked) HuangguoColors.AccentSoftBg
                                    else HuangguoColors.SandContainer
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isCurrentPageBookmarked) HuangguoColors.MangoGold
                                    else Color.Transparent,
                                    shape = RoundedCornerShape(999.dp)
                                )
                                .clickable { onToggleBookmark(activePageIndex) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = if (isCurrentPageBookmarked) "取消书签" else "添加书签",
                                tint = if (isCurrentPageBookmarked) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        // 右侧：条漫/页漫切换胶囊
                        val nextFormat = if (chapter.format == ComicFormat.WEBTOON_STRIP) {
                            ComicFormat.MANGA_PAGE
                        } else {
                            ComicFormat.WEBTOON_STRIP
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SurfaceCard)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(999.dp))
                                .clickable(enabled = !isBusy) { onToggleFormat(nextFormat) }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = if (chapter.format == ComicFormat.WEBTOON_STRIP) "条漫" else "页漫",
                                color = HuangguoColors.MangoGold,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // 右侧：章节管理与导出菜单
                        Box {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(HuangguoColors.SandContainer)
                                    .clickable { showExportMenu = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "章节管理与导出",
                                    tint = HuangguoColors.TextPrimary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            DropdownMenu(
                                expanded = showExportMenu,
                                onDismissRequest = { showExportMenu = false },
                                containerColor = HuangguoColors.SurfaceCard
                            ) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "+ 新建一话",
                                            color = HuangguoColors.MangoGold,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        onCreateNewChapter()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "重命名",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        showRenameDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "分享本话",
                                            color = HuangguoColors.TextPrimary,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                    },
                                    onClick = {
                                        showExportMenu = false
                                        onShareChapter()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = null,
                                                tint = HuangguoColors.MangoGold,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = "转动态漫…",
                                                color = HuangguoColors.TextPrimary,
                                                fontSize = 13.5.sp,
                                                fontWeight = FontWeight.Medium
                                            )
                                        }
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        onConvertToMotionComic()
                                    }
                                )
                                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                                DropdownMenuItem(
                                    text = {
                                        ExportMenuRow(
                                            title = "导出长图（Webtoon）",
                                            exported = chapter.exportedStripPaths.isNotEmpty()
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        onExportStrips()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        ExportMenuRow(
                                            title = "导出 PDF 漫画册",
                                            exported = chapter.exportedPdfPath.isNotBlank()
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        onExportPdf()
                                    }
                                )
                                DropdownMenuItem(
                                    text = {
                                        ExportMenuRow(
                                            title = "导出 CBZ 归档包",
                                            exported = chapter.exportedCbzPath.isNotBlank()
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        onExportCbz()
                                    }
                                )
                                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "删除本话",
                                            color = HuangguoColors.CrimsonHot,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        showExportMenu = false
                                        showDeleteChapterConfirm = true
                                    }
                                )
                            }
                        }
                    }

                    // 状态进度条（含「取消生成」按钮）
                    if (isBusy || statusMessage.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isBusy) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
                                .padding(horizontal = 16.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = HuangguoColors.MangoGold
                                )
                            }
                            Text(
                                text = statusMessage.ifBlank { "正在处理漫画渲染任务…" },
                                color = if (isBusy) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isBusy) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.SurfaceCard)
                                        .border(1.dp, HuangguoColors.MangoGold, RoundedCornerShape(999.dp))
                                        .clickable(onClick = onCancelBusy)
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "取消生成",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }

                    // 多话横向切换条
                    if (chapters.size > 1) {
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(chapters, key = { it.id }) { item ->
                                val selected = item.id == chapter.id
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = 1.dp,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(999.dp)
                                        )
                                        .clickable { if (!selected) onSelectChapter(item.id) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Text(
                                        text = "第${item.chapterNumber}话",
                                        color = if (selected) Color.White else HuangguoColors.TextPrimary,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (item.title.isNotBlank()) {
                                        Text(
                                            text = item.title,
                                            color = if (selected) Color.White.copy(alpha = 0.88f) else HuangguoColors.TextMuted,
                                            fontSize = 11.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 110.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            androidx.compose.runtime.key(chapter.projectId, chapter.id, chapter.format) {
            when (chapter.format) {
                ComicFormat.WEBTOON_STRIP -> {
                    WebtoonStripReaderView(
                        chapterId = chapter.id,
                        panels = chapter.panels,
                        missingCount = missingCount,
                        isBusy = isBusy,
                        initialPanelIndex = restoredPanelIndex,
                        onActivePageChanged = ::showPage,
                        onToggleImmersive = { isImmersive = !isImmersive },
                        onPanelPreviewClick = { viewingPanelId = it.id },
                        onPanelEditClick = { editingPanelId = it.id },
                        onRenderMissingPanels = onRenderMissingPanels,
                        onRegeneratePanel = { panelId -> onRegeneratePanel(panelId, null) }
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
                        initialPanelIndex = restoredPanelIndex,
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
            onRegenerate = { promptOverride ->
                onRegeneratePanel(editingPanel.id, promptOverride)
                editingPanelId = null
            },
            onMoveUp = { onMovePanelUp(editingPanel.id) },
            onMoveDown = { onMovePanelDown(editingPanel.id) },
            onDeletePanel = {
                val targetId = editingPanel.id
                editingPanelId = null
                onDeletePanel(targetId)
            },
            onReplacePanelImage = onReplacePanelImage?.let { replace -> { replace(editingPanel.id) } },
            onSharePanel = { onSharePanel(editingPanel.id) }
        )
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

@Composable
private fun RenameChapterDialog(
    initialTitle: String,
    chapterNumber: Int,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var titleDraft by remember(initialTitle) { mutableStateOf(initialTitle) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceCard,
        titleContentColor = HuangguoColors.TextPrimary,
        textContentColor = HuangguoColors.TextSecondary,
        title = {
            Text(
                text = "重命名第${chapterNumber}话",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            OutlinedTextField(
                value = titleDraft,
                onValueChange = { titleDraft = it },
                singleLine = true,
                label = { Text("章节标题") },
                shape = RoundedCornerShape(12.dp),
                colors = warmPaperFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmed = titleDraft.trim()
                    if (trimmed.isNotEmpty()) {
                        onConfirm(trimmed)
                    }
                },
                enabled = titleDraft.trim().isNotEmpty(),
                shape = RoundedCornerShape(999.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                )
            ) {
                Text(text = "保存", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = "取消", color = HuangguoColors.TextSecondary)
            }
        }
    )
}

@Composable
private fun ExportMenuRow(
    title: String,
    exported: Boolean
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium
        )
        if (exported) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "已导出",
                tint = HuangguoColors.EmeraldDone,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun WebtoonStripReaderView(
    chapterId: String,
    panels: List<ComicPanel>,
    missingCount: Int,
    isBusy: Boolean,
    initialPanelIndex: Int?,
    onActivePageChanged: (Int) -> Unit,
    onToggleImmersive: () -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    onRenderMissingPanels: () -> Unit,
    onRegeneratePanel: (String) -> Unit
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
    val firstIndex = panels.indexOfFirst { it.panelIndex == initialPanelIndex }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (firstIndex < 0) 0 else firstIndex + bannerOffset)

    // 支持从聊天缩略图直达指定分格
    LaunchedEffect(chapterId, initialPanelIndex, panels.isEmpty()) {
        if (initialPanelIndex != null && panels.isNotEmpty()) {
            val matchedIdx = panels.indexOfFirst { it.panelIndex == initialPanelIndex }
                .takeIf { it >= 0 }
                ?: initialPanelIndex.coerceIn(0, panels.lastIndex)
            listState.scrollToItem(matchedIdx + bannerOffset)
        }
    }

    val currentVisiblePanelIdx by remember(panels.size, bannerOffset) {
        derivedStateOf {
            (listState.firstVisibleItemIndex - bannerOffset).coerceIn(0, panels.lastIndex)
        }
    }
    val readingProgress = remember(currentVisiblePanelIdx, panels.size) {
        if (panels.isEmpty()) 0f else (currentVisiblePanelIdx + 1).toFloat() / panels.size.toFloat()
    }

    LaunchedEffect(currentVisiblePanelIdx, panels) {
        val pageIdx = panels.getOrNull(currentVisiblePanelIdx)?.pageIndex?.coerceAtLeast(0) ?: 0
        onActivePageChanged(pageIdx)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        LinearProgressIndicator(
            progress = { readingProgress.coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp),
            color = HuangguoColors.MangoGold,
            trackColor = HuangguoColors.SandContainer
        )

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { onToggleImmersive() })
                },
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                                text = "还有 $missingCount 格待绘制",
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
                }
            }

            items(panels, key = { it.id }) { panel ->
                WebtoonPanelCard(
                    panel = panel,
                    isBusy = isBusy,
                    onImageClick = {
                        if (panel.imagePath.isNotBlank()) {
                            onPanelPreviewClick(panel)
                        } else {
                            onPanelEditClick(panel)
                        }
                    },
                    onEditClick = { onPanelEditClick(panel) },
                    onRenderMissingPanels = onRenderMissingPanels,
                    onRegenerateSingle = { onRegeneratePanel(panel.id) }
                )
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
    onImageClick: () -> Unit,
    onEditClick: () -> Unit,
    onRenderMissingPanels: () -> Unit,
    onRegenerateSingle: () -> Unit
) {
    val context = LocalContext.current
    val imagePath = panel.imagePath
    val aspectRatio = remember(panel.aspect) {
        val w = panel.aspect.widthRatio.coerceAtLeast(1f)
        val h = panel.aspect.heightRatio.coerceAtLeast(1f)
        (w / h).coerceIn(0.45f, 2.2f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .background(HuangguoColors.InsetSurface)
                .clickable(onClick = onImageClick)
        ) {
            val containerWidth = maxWidth
            val containerHeight = maxHeight

            if (imagePath.isNotBlank()) {
                val model = remember(imagePath, panel.revision) {
                    resolveComicImageModel(imagePath)
                }
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(model)
                        .memoryCacheKey("${panel.id}_r${panel.revision}_$imagePath")
                        .crossfade(true)
                        .build(),
                    contentDescription = "第${panel.panelIndex + 1}格漫画",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                WarmPaperPanelPlaceholder(
                    panel = panel,
                    isBusy = isBusy,
                    onRenderAll = onRenderMissingPanels,
                    onRenderSingle = onRegenerateSingle
                )
            }

            // 实时轻量气泡预览叠层（0 费用即时反映气泡修改）
            panel.bubbles.forEach { bubble ->
                if (bubble.text.isNotBlank()) {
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
                    text = "#${panel.panelIndex + 1}",
                    color = Color.White,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold
                )
                if (panel.status == ComicPanelStatus.RENDERING) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(10.dp),
                        strokeWidth = 1.5.dp,
                        color = Color.White
                    )
                }
            }
        }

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
        val (badgeBg, badgeInk, badgeText) = when (panel.status) {
            ComicPanelStatus.PENDING -> Triple(HuangguoColors.SandContainer, HuangguoColors.TextSecondary, "待生成")
            ComicPanelStatus.RENDERING -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "正在绘制…")
            ComicPanelStatus.READY -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已就绪")
            ComicPanelStatus.FAILED -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "生成失败")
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

@Composable
private fun BubblePreviewOverlay(
    bubble: ComicSpeechBubble,
    containerWidth: androidx.compose.ui.unit.Dp,
    containerHeight: androidx.compose.ui.unit.Dp
) {
    val alignment = when (bubble.anchor) {
        ComicBubbleAnchor.TOP_LEFT -> Alignment.TopStart
        ComicBubbleAnchor.TOP_CENTER -> Alignment.TopCenter
        ComicBubbleAnchor.TOP_RIGHT -> Alignment.TopEnd
        ComicBubbleAnchor.BOTTOM_LEFT -> Alignment.BottomStart
        ComicBubbleAnchor.BOTTOM_CENTER -> Alignment.BottomCenter
        ComicBubbleAnchor.BOTTOM_RIGHT -> Alignment.BottomEnd
        ComicBubbleAnchor.CUSTOM -> Alignment.TopStart
    }

    val shape = when (bubble.type) {
        ComicBubbleType.NARRATION -> RoundedCornerShape(6.dp)
        ComicBubbleType.SHOUT -> RoundedCornerShape(10.dp)
        ComicBubbleType.THOUGHT -> RoundedCornerShape(999.dp)
        ComicBubbleType.SFX -> RoundedCornerShape(8.dp)
        ComicBubbleType.WHISPER -> RoundedCornerShape(999.dp)
        ComicBubbleType.SPEECH -> RoundedCornerShape(14.dp)
    }

    val (bgColor, borderColor, textColor) = when (bubble.type) {
        ComicBubbleType.SPEECH -> Triple(Color.White.copy(alpha = 0.94f), HuangguoColors.TextPrimary, HuangguoColors.TextPrimary)
        ComicBubbleType.SHOUT -> Triple(HuangguoColors.ErrorSoftBg.copy(alpha = 0.96f), HuangguoColors.CrimsonHot, HuangguoColors.CrimsonHot)
        ComicBubbleType.THOUGHT -> Triple(HuangguoColors.InsetSurface.copy(alpha = 0.93f), HuangguoColors.TextMuted, HuangguoColors.TextSecondary)
        ComicBubbleType.WHISPER -> Triple(Color.White.copy(alpha = 0.88f), HuangguoColors.TextMuted, HuangguoColors.TextSecondary)
        ComicBubbleType.NARRATION -> Triple(HuangguoColors.WarningSoftBg.copy(alpha = 0.95f), HuangguoColors.DecisionStroke, HuangguoColors.TextPrimary)
        ComicBubbleType.SFX -> Triple(HuangguoColors.MangoGold.copy(alpha = 0.92f), Color.White, Color.White)
    }

    val customModifier = if (bubble.anchor == ComicBubbleAnchor.CUSTOM) {
        val xFrac = bubble.normalizedX.coerceIn(0.05f, 0.72f)
        val yFrac = bubble.normalizedY.coerceIn(0.05f, 0.78f)
        Modifier.offset(
            x = containerWidth * xFrac,
            y = containerHeight * yFrac
        )
    } else {
        Modifier.padding(10.dp)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .align(alignment)
                .then(customModifier)
                .widthIn(max = (containerWidth * 0.68f).coerceAtLeast(120.dp))
                .clip(shape)
                .background(bgColor)
                .border(
                    width = if (bubble.type == ComicBubbleType.SHOUT) 1.5.dp else 1.dp,
                    color = borderColor,
                    shape = shape
                )
                .padding(horizontal = 9.dp, vertical = 5.dp)
        ) {
            val displayText = if (bubble.speaker.isNotBlank() && bubble.type != ComicBubbleType.SFX && bubble.type != ComicBubbleType.NARRATION) {
                "${bubble.speaker}：${bubble.text}"
            } else {
                bubble.text
            }
            val safeScale = bubble.fontScale.coerceIn(0.75f, 1.5f)
            Text(
                text = displayText,
                color = textColor,
                fontSize = (11.5f * safeScale).sp,
                lineHeight = (15f * safeScale).sp,
                fontWeight = when (bubble.type) {
                    ComicBubbleType.SHOUT, ComicBubbleType.SFX -> FontWeight.ExtraBold
                    else -> FontWeight.Medium
                },
                fontStyle = if (bubble.type == ComicBubbleType.THOUGHT) FontStyle.Italic else FontStyle.Normal,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MangaPageReaderView(
    chapterId: String,
    pages: List<ComicPage>,
    panels: List<ComicPanel>,
    isBusy: Boolean,
    isImmersive: Boolean,
    isRightToLeft: Boolean,
    bookmarkedPages: Set<Int>,
    initialPanelIndex: Int?,
    onActivePageChanged: (Int) -> Unit,
    onToggleImmersive: () -> Unit,
    onToggleBookmark: (Int) -> Unit,
    onChangePageLayout: (Int, ComicPageLayoutTemplate) -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    onRenderMissingPanels: () -> Unit
) {
    val panelById = remember(panels) { panels.associateBy { it.id } }

    // 若 pages 尚未生成，则按 panel.pageIndex（或每 4 格一页）构建预览分页
    val effectivePages = remember(pages, panels) {
        if (pages.isNotEmpty()) {
            pages.sortedBy { it.pageIndex }
        } else if (panels.isNotEmpty()) {
            val grouped = panels.groupBy { it.pageIndex.coerceAtLeast(0) }
            if (grouped.size > 1) {
                grouped.entries.sortedBy { it.key }.map { (pageIdx, pagePanels) ->
                    ComicPage(
                        pageIndex = pageIdx,
                        panelIds = pagePanels.map { it.id },
                        renderedPagePath = ""
                    )
                }
            } else {
                panels.chunked(4).mapIndexed { idx, chunk ->
                    ComicPage(
                        pageIndex = idx,
                        panelIds = chunk.map { it.id },
                        renderedPagePath = ""
                    )
                }
            }
        } else {
            emptyList()
        }
    }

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

    val initialPagerPage = remember(chapterId, initialPanelIndex, effectivePages, panels) {
        if (initialPanelIndex == null) {
            0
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
    val activeZoom = remember(currentPage.pageIndex, currentPage.renderedPagePath) { mutableFloatStateOf(1f) }
    val isBookmarked = currentPage.pageIndex in bookmarkedPages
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
            userScrollEnabled = activeZoom.floatValue <= ZOOM_THRESHOLD,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { pagePos ->
            val page = effectivePages[pagePos]
            val pagePanels = remember(page, panelById) {
                page.panelIds.mapNotNull { panelById[it] }
            }
            MangaSinglePageContent(
                page = page,
                rightToLeft = isRightToLeft,
                displayPageNumber = pagePos + 1,
                pagePanels = pagePanels,
                isBusy = isBusy,
                zoom = if (pagePos == safePageIdx) activeZoom else remember(pagePos) { mutableFloatStateOf(1f) },
                onToggleImmersive = onToggleImmersive,
                onPanelPreviewClick = onPanelPreviewClick,
                onPanelEditClick = onPanelEditClick,
                onRenderMissingPanels = onRenderMissingPanels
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
                    fun target(left: Boolean) = comicPageTarget(safePageIdx, effectivePages.size, isRightToLeft, left, activeZoom.floatValue)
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
                            if (isRightToLeft) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(HuangguoColors.AccentSoftBg)
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = "右→左",
                                        color = HuangguoColors.MangoGold,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Rounded.Star,
                                contentDescription = if (isBookmarked) "已加书签" else "加入书签",
                                tint = if (isBookmarked) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .clickable { onToggleBookmark(currentPage.pageIndex) }
                            )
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
    rightToLeft: Boolean,
    displayPageNumber: Int,
    pagePanels: List<ComicPanel>,
    isBusy: Boolean,
    zoom: MutableFloatState,
    onToggleImmersive: () -> Unit,
    onPanelPreviewClick: (ComicPanel) -> Unit,
    onPanelEditClick: (ComicPanel) -> Unit,
    onRenderMissingPanels: () -> Unit
) {
    val context = LocalContext.current
    val renderedPagePath = page.renderedPagePath
    var readable by remember(renderedPagePath) { mutableStateOf(false) }
    LaunchedEffect(renderedPagePath) {
        readable = renderedPagePath.isNotBlank() && withContext(Dispatchers.IO) {
            ComicExporter.isDecodableImage(File(renderedPagePath))
        }
    }
    var zoomScale by zoom
    var panOffset by remember(page.pageIndex, renderedPagePath, zoom) { mutableStateOf(Offset.Zero) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState(), enabled = zoomScale <= ZOOM_THRESHOLD)
            .pointerInput(page.pageIndex) {
                detectTapGestures(onTap = { onToggleImmersive() })
            }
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
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(page.pageIndex, renderedPagePath, zoom) {
                        detectTapGestures(
                            onTap = { onToggleImmersive() },
                            onDoubleTap = {
                                if (zoomScale > ZOOM_THRESHOLD) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2f
                                }
                            }
                        )
                    }
                    .pointerInput(page.pageIndex, renderedPagePath, zoom) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            do {
                                val event = awaitPointerEvent()
                                val zoomChange = event.calculateZoom()
                                val panChange = event.calculatePan()
                                val isPinching = event.changes.size >= 2 && abs(zoomChange - 1f) > 0.005f
                                if (isPinching || zoomScale > ZOOM_THRESHOLD) {
                                    val nextScale = (zoomScale * zoomChange).coerceIn(1f, 3f)
                                    zoomScale = nextScale
                                    if (nextScale <= ZOOM_THRESHOLD) {
                                        panOffset = Offset.Zero
                                    } else {
                                        val maxX = (viewportSize.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                        val maxY = (viewportSize.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                        panOffset = Offset(
                                            x = (panOffset.x + panChange.x).coerceIn(-maxX, maxX),
                                            y = (panOffset.y + panChange.y).coerceIn(-maxY, maxY)
                                        )
                                    }
                                    event.changes.forEach { change ->
                                        if (change.pressed) change.consume()
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    .padding(6.dp)
            ) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(resolveComicImageModel(renderedPagePath))
                        .crossfade(true)
                        .build(),
                    contentDescription = "第${displayPageNumber}页漫画",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                )

                if (zoomScale > ZOOM_THRESHOLD) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.TextPrimary.copy(alpha = 0.72f))
                            .clickable {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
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

            // 页下分格快捷查看/气泡编辑条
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
                                text = "第 ${panel.panelIndex + 1} 格（${panel.bubbles.size} 气泡）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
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
                        text = "可先点选下方分格查看大图或微调气泡，再一键合成页漫成品。",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.5.sp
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
                        text = "合成页漫",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(0.72f)) {
                val rects = ComicLayoutEngine.computePagePanelRects(page.layoutTemplate, 1080f, 1500f, rightToLeft = rightToLeft)
                pagePanels.zip(rects).forEach { (panel, rect) ->
                            MangaGridPreviewCell(
                                panel = panel,
                                onImageClick = {
                                    if (panel.imagePath.isNotBlank()) {
                                        onPanelPreviewClick(panel)
                                    } else {
                                        onPanelEditClick(panel)
                                    }
                                },
                                onEditClick = { onPanelEditClick(panel) },
                                modifier = Modifier.offset(maxWidth * (rect.left / 1080f), maxHeight * (rect.top / 1500f))
                                    .size(maxWidth * (rect.width / 1080f), maxHeight * (rect.height / 1500f))
                            )
                }
            }
        }
    }
}

@Composable
private fun MangaGridPreviewCell(
    panel: ComicPanel,
    onImageClick: () -> Unit,
    onEditClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imagePath = panel.imagePath

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.85f)
                .background(HuangguoColors.InsetSurface)
                .clickable(onClick = onImageClick),
            contentAlignment = Alignment.Center
        ) {
            if (imagePath.isNotBlank()) {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(resolveComicImageModel(imagePath))
                        .memoryCacheKey("${panel.id}_grid_r${panel.revision}_$imagePath")
                        .crossfade(true)
                        .build(),
                    contentDescription = "第${panel.panelIndex + 1}格预览",
                    contentScale = ContentScale.Crop,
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
                    text = "#${panel.panelIndex + 1}",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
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
                text = "${panel.bubbles.size} 个气泡",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "编辑",
                color = HuangguoColors.MangoGold,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * 单格大图灯箱：
 * 支持双指捏合缩放（1f..3f）、拖动平移及双击缩放重置（2f <-> 1f），
 * 让用户先清晰审阅画面与气泡，再一键进入「编辑此格」或「分享此格」。
 */
@Composable
private fun ComicPanelLightboxDialog(
    panel: ComicPanel,
    onDismiss: () -> Unit,
    onEditPanel: () -> Unit,
    onSharePanel: () -> Unit
) {
    val context = LocalContext.current
    var zoomScale by remember(panel.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(panel.id) { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val aspectRatio = remember(panel.aspect) {
        val w = panel.aspect.widthRatio.coerceAtLeast(1f)
        val h = panel.aspect.heightRatio.coerceAtLeast(1f)
        (w / h).coerceIn(0.45f, 2.2f)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HuangguoColors.TextPrimary.copy(alpha = 0.94f))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // 中央可缩放画布
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(panel.id) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (zoomScale > ZOOM_THRESHOLD) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    zoomScale = 2f
                                }
                            }
                        )
                    }
                    .pointerInput(panel.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (zoomScale * zoom).coerceIn(1f, 3f)
                            zoomScale = nextScale
                            if (nextScale <= ZOOM_THRESHOLD) {
                                panOffset = Offset.Zero
                            } else {
                                val maxX = (canvasSize.width * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                val maxY = (canvasSize.height * (nextScale - 1f) / 2f).coerceAtLeast(0f)
                                panOffset = Offset(
                                    x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                                    y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    }
                    .padding(horizontal = 14.dp, vertical = 64.dp),
                contentAlignment = Alignment.Center
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspectRatio)
                        .graphicsLayer(
                            scaleX = zoomScale,
                            scaleY = zoomScale,
                            translationX = panOffset.x,
                            translationY = panOffset.y
                        )
                        .clip(RoundedCornerShape(14.dp))
                        .background(HuangguoColors.InsetSurface)
                ) {
                    val containerWidth = maxWidth
                    val containerHeight = maxHeight

                    if (panel.imagePath.isNotBlank()) {
                        val model = remember(panel.imagePath, panel.revision) {
                            resolveComicImageModel(panel.imagePath)
                        }
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(model)
                                .memoryCacheKey("${panel.id}_lightbox_r${panel.revision}_${panel.imagePath}")
                                .crossfade(true)
                                .build(),
                            contentDescription = "第${panel.panelIndex + 1}格大图预览",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    panel.bubbles.forEach { bubble ->
                        if (bubble.text.isNotBlank()) {
                            BubblePreviewOverlay(
                                bubble = bubble,
                                containerWidth = containerWidth,
                                containerHeight = containerHeight
                            )
                        }
                    }
                }
            }

            // 顶部信息与关闭栏
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "第 ${panel.panelIndex + 1} 格 · 大图审阅",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    val subtitle = buildList {
                        if (panel.cameraAngle.isNotBlank()) add(panel.cameraAngle)
                        add(panel.aspect.ratioLabel)
                        add(String.format(Locale.US, "%.1fx", zoomScale))
                    }.joinToString(" · ")
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.5.sp
                    )
                }

                if (zoomScale > ZOOM_THRESHOLD) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.16f))
                            .clickable {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = "重置缩放",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭大图",
                        tint = Color.White
                    )
                }
            }

            // 底部动作条：分享此格 / 编辑此格
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onSharePanel,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.White.copy(alpha = 0.10f),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "分享此格",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Button(
                    onClick = onEditPanel,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HuangguoColors.MangoGold,
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(vertical = 11.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "编辑此格",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private data class BubbleTailPreset(
    val label: String,
    val x: Float?,
    val y: Float?
)

private val BUBBLE_TAIL_PRESETS = listOf(
    BubbleTailPreset("无尾针", null, null),
    BubbleTailPreset("左下", 0.20f, 0.85f),
    BubbleTailPreset("中下", 0.50f, 0.88f),
    BubbleTailPreset("右下", 0.80f, 0.85f),
    BubbleTailPreset("左中", 0.12f, 0.50f),
    BubbleTailPreset("右中", 0.88f, 0.50f)
)

private fun matchesTailPreset(bubble: ComicSpeechBubble, preset: BubbleTailPreset): Boolean {
    if (preset.x == null || preset.y == null) {
        return bubble.tailTowardX == null || bubble.tailTowardY == null
    }
    val bx = bubble.tailTowardX ?: return false
    val by = bubble.tailTowardY ?: return false
    return abs(bx - preset.x) <= 0.08f && abs(by - preset.y) <= 0.08f
}

/**
 * 单格气泡与元数据轻编辑弹窗：
 * 支持增删改当前分格的 ComicSpeechBubble（说话人、对白文本、气泡类型、含 CUSTOM 的停靠方位与 X/Y 滑块、
 * 字号缩放滑块、尾针方向预设），编辑分格元数据（镜头、登场角色、画幅比例），
 * 提供分格动作条（上移/下移/删格/从相册换图/分享此格），以及可折叠的「微调画面提示词并重绘此格」区域。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicPanelEditorDialog(
    panel: ComicPanel,
    chapterVersion: Long,
    isBusy: Boolean = false,
    onDismiss: () -> Unit,
    onSave: suspend (ComicPanel, ComicPanel) -> Result<Unit>,
    onRegenerate: (promptOverride: String?) -> Unit,
    canMoveUp: Boolean = true,
    canMoveDown: Boolean = true,
    onMoveUp: () -> Unit = {},
    onMoveDown: () -> Unit = {},
    onDeletePanel: () -> Unit = {},
    onReplacePanelImage: (() -> Unit)? = null,
    onSharePanel: () -> Unit = {}
) {
    val expected = remember(panel.id) { panel }
    val scope = rememberCoroutineScope()
    var saving by remember(panel.id) { mutableStateOf(false) }
    var saveFailed by remember(panel.id) { mutableStateOf(false) }
    val editableBubbles = remember(panel.id) {
        mutableStateListOf<ComicSpeechBubble>().apply { addAll(panel.bubbles) }
    }
    var showPromptSection by remember(panel.id) { mutableStateOf(false) }
    var showMetadataSection by remember(panel.id) { mutableStateOf(false) }
    var showDeletePanelConfirm by remember(panel, chapterVersion) { mutableStateOf(false) }

    var promptDraft by remember(panel.id, panel.visualPrompt) { mutableStateOf(panel.visualPrompt) }
    var cameraAngleDraft by remember(panel.id) { mutableStateOf(panel.cameraAngle) }
    var charactersDraft by remember(panel.id) {
        mutableStateOf(panel.characterNames.joinToString(", "))
    }
    var aspectDraft by remember(panel.id) { mutableStateOf(panel.aspect) }

    val allAnchors = remember { ComicBubbleAnchor.entries.toList() }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .imePadding()
                .navigationBarsPadding()
                .padding(vertical = 16.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 弹窗顶栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "第 ${panel.panelIndex + 1} 格 · 气泡与分格编辑",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when {
                                saveFailed -> "保存失败，分格可能已变化。修改已保留，请核对后重试。"
                                isBusy -> "漫画任务进行中，完成后可保存修改"
                                else -> "修改气泡与元数据不重新生图，0 费用即时生效"
                            },
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                    IconButton(onClick = { if (!saving) onDismiss() }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 分格快捷动作条：上移 / 下移 / 删格 / 从相册换图 / 分享此格
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.InsetSurface)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PanelActionChip(
                        label = "上移",
                        enabled = canMoveUp && !isBusy && !saving,
                        onClick = onMoveUp
                    )
                    PanelActionChip(
                        label = "下移",
                        enabled = canMoveDown && !isBusy && !saving,
                        onClick = onMoveDown
                    )
                    if (onReplacePanelImage != null) PanelActionChip(
                        label = "从相册换图",
                        enabled = !isBusy,
                        onClick = onReplacePanelImage
                    )
                    PanelActionChip(
                        label = "分享此格",
                        enabled = true,
                        onClick = onSharePanel
                    )
                    PanelActionChip(
                        label = "删格",
                        enabled = !isBusy && !saving,
                        isDestructive = true,
                        onClick = { showDeletePanelConfirm = true }
                    )
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 主体可滚动编辑区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (editableBubbles.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.InsetSurface)
                                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "当前分格暂无对白气泡，点击下方「添加气泡」即可新增。",
                                color = HuangguoColors.TextMuted,
                                fontSize = 12.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    } else {
                        editableBubbles.forEachIndexed { idx, bubble ->
                            BubbleEditorCard(
                                index = idx,
                                bubble = bubble,
                                anchors = allAnchors,
                                onUpdate = { updated -> editableBubbles[idx] = updated },
                                onDelete = { editableBubbles.removeAt(idx) }
                            )
                        }
                    }

                    // 添加气泡按钮
                    OutlinedButton(
                        onClick = {
                            val defaultAnchor = if (editableBubbles.size % 2 == 0) {
                                ComicBubbleAnchor.TOP_LEFT
                            } else {
                                ComicBubbleAnchor.BOTTOM_RIGHT
                            }
                            editableBubbles.add(
                                ComicSpeechBubble(
                                    id = "bubble_${UUID.randomUUID().toString().take(8)}",
                                    speaker = panel.characterNames.firstOrNull().orEmpty(),
                                    text = "",
                                    type = ComicBubbleType.SPEECH,
                                    anchor = defaultAnchor,
                                    normalizedX = defaultAnchor.defaultX,
                                    normalizedY = defaultAnchor.defaultY,
                                    tailTowardX = null,
                                    tailTowardY = null,
                                    fontScale = 1.0f
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = HuangguoColors.SurfaceCard,
                            contentColor = HuangguoColors.MangoGold
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "添加气泡",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    // 折叠区：分格元数据编辑（镜头 / 登场角色 / 画幅比例）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showMetadataSection = !showMetadataSection }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "分格元数据（镜头 / 角色 / 画幅）",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showMetadataSection) {
                                    Icons.Rounded.KeyboardArrowUp
                                } else {
                                    Icons.Rounded.KeyboardArrowDown
                                },
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        AnimatedVisibility(visible = showMetadataSection) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedTextField(
                                    value = cameraAngleDraft,
                                    onValueChange = { cameraAngleDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("镜头角度（cameraAngle）") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                OutlinedTextField(
                                    value = charactersDraft,
                                    onValueChange = { charactersDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    label = { Text("登场角色（英文或中文逗号分隔）") },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )

                                Text(
                                    text = "分格画幅比例",
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    ComicPanelAspect.entries.forEach { aspect ->
                                        WarmSelectablePill(
                                            label = aspect.ratioLabel,
                                            selected = aspectDraft == aspect,
                                            onClick = { aspectDraft = aspect }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 折叠区：微调画面提示词并重绘此格
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showPromptSection = !showPromptSection }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = HuangguoColors.MangoGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "微调画面提示词并重绘此格",
                                color = HuangguoColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                imageVector = if (showPromptSection) {
                                    Icons.Rounded.KeyboardArrowUp
                                } else {
                                    Icons.Rounded.KeyboardArrowDown
                                },
                                contentDescription = null,
                                tint = HuangguoColors.TextMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        AnimatedVisibility(visible = showPromptSection) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (panel.safeZoneHint.isNotBlank()) {
                                    Text(
                                        text = "构图留白提示：${panel.safeZoneHint}",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp
                                    )
                                }
                                OutlinedTextField(
                                    value = promptDraft,
                                    onValueChange = { promptDraft = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    label = { Text("画面提示词") },
                                    minLines = 3,
                                    maxLines = 6,
                                    shape = RoundedCornerShape(12.dp),
                                    colors = warmPaperFieldColors()
                                )
                                Button(
                                    onClick = {
                                        val trimmed = promptDraft.trim()
                                        val override = trimmed.takeIf { it.isNotBlank() && it != panel.visualPrompt }
                                        onRegenerate(override)
                                    },
                                    enabled = !isBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = HuangguoColors.SandContainer,
                                        contentColor = HuangguoColors.TextPrimary
                                    )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "按提示词重绘此格",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 底部保存动作条
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { if (!saving) onDismiss() }) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = {
                            if (saving || isBusy) return@Button
                            val parsedCharacters = charactersDraft
                                .split(",", "，")
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                            val trimmedCamera = cameraAngleDraft.trim()
                            val draft = expected.copy(cameraAngle = trimmedCamera, characterNames = parsedCharacters,
                                aspect = aspectDraft, bubbles = editableBubbles.filter { it.text.isNotBlank() })
                            saving = true
                            scope.launch {
                                try {
                                    saveFailed = onSave(expected, draft).isFailure
                                    if (!saveFailed) onDismiss()
                                } finally { saving = false }
                            }
                        },
                        enabled = !isBusy && !saving,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = "保存修改（0 费用即时生效）",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    if (showDeletePanelConfirm) {
        AlertDialog(
            onDismissRequest = { showDeletePanelConfirm = false },
            containerColor = HuangguoColors.SurfaceCard,
            titleContentColor = HuangguoColors.TextPrimary,
            textContentColor = HuangguoColors.TextSecondary,
            title = {
                Text(
                    text = "删除第 ${panel.panelIndex + 1} 格？",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "确认从此话中移除该分格及其对白气泡吗？",
                    fontSize = 13.5.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showDeletePanelConfirm = false
                        onDeletePanel()
                    },
                    enabled = !isBusy && !saving,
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
                TextButton(onClick = { showDeletePanelConfirm = false }) {
                    Text(text = "取消", color = HuangguoColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun PanelActionChip(
    label: String,
    enabled: Boolean,
    isDestructive: Boolean = false,
    onClick: () -> Unit
) {
    val bgColor = when {
        !enabled -> HuangguoColors.InsetSurface
        isDestructive -> HuangguoColors.ErrorSoftBg
        else -> HuangguoColors.SurfaceCard
    }
    val borderColor = when {
        !enabled -> HuangguoColors.BorderSubtle
        isDestructive -> HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
        else -> HuangguoColors.BorderSubtle
    }
    val textColor = when {
        !enabled -> HuangguoColors.TextMuted
        isDestructive -> HuangguoColors.CrimsonHot
        else -> HuangguoColors.TextPrimary
    }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleEditorCard(
    index: Int,
    bubble: ComicSpeechBubble,
    anchors: List<ComicBubbleAnchor>,
    onUpdate: (ComicSpeechBubble) -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "气泡 ${index + 1}",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold
            )
            IconButton(
                onClick = onDelete,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = "删除气泡",
                    tint = HuangguoColors.CrimsonHot,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        OutlinedTextField(
            value = bubble.speaker,
            onValueChange = { onUpdate(bubble.copy(speaker = it)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("说话人（旁白/拟声可留空）") },
            shape = RoundedCornerShape(12.dp),
            colors = warmPaperFieldColors()
        )

        OutlinedTextField(
            value = bubble.text,
            onValueChange = { onUpdate(bubble.copy(text = it)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            maxLines = 4,
            label = { Text("对白文本") },
            shape = RoundedCornerShape(12.dp),
            colors = warmPaperFieldColors()
        )

        // 气泡类型胶囊
        Text(
            text = "气泡类型",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ComicBubbleType.entries.forEach { type ->
                val selected = bubble.type == type
                WarmSelectablePill(
                    label = type.label,
                    selected = selected,
                    onClick = { onUpdate(bubble.copy(type = type)) }
                )
            }
        }

        // 停靠方位胶囊（含 CUSTOM 自定义坐标）
        Text(
            text = "停靠方位",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            anchors.forEach { anchor ->
                val selected = bubble.anchor == anchor
                WarmSelectablePill(
                    label = anchor.label,
                    selected = selected,
                    onClick = {
                        if (anchor == ComicBubbleAnchor.CUSTOM) {
                            onUpdate(
                                bubble.copy(
                                    anchor = anchor,
                                    normalizedX = bubble.normalizedX.coerceIn(0.1f, 0.9f),
                                    normalizedY = bubble.normalizedY.coerceIn(0.1f, 0.9f)
                                )
                            )
                        } else {
                            onUpdate(
                                bubble.copy(
                                    anchor = anchor,
                                    normalizedX = anchor.defaultX,
                                    normalizedY = anchor.defaultY
                                )
                            )
                        }
                    }
                )
            }
        }

        // CUSTOM 坐标滑块（X / Y：0.1f..0.9f）
        if (bubble.anchor == ComicBubbleAnchor.CUSTOM) {
            val clampedX = bubble.normalizedX.coerceIn(0.1f, 0.9f)
            val clampedY = bubble.normalizedY.coerceIn(0.1f, 0.9f)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.InsetSurface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "水平位置 X：${(clampedX * 100).roundToInt()}%",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = clampedX,
                    onValueChange = { onUpdate(bubble.copy(normalizedX = it.coerceIn(0.1f, 0.9f))) },
                    valueRange = 0.1f..0.9f,
                    colors = warmPaperSliderColors()
                )
                Text(
                    text = "垂直位置 Y：${(clampedY * 100).roundToInt()}%",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium
                )
                Slider(
                    value = clampedY,
                    onValueChange = { onUpdate(bubble.copy(normalizedY = it.coerceIn(0.1f, 0.9f))) },
                    valueRange = 0.1f..0.9f,
                    colors = warmPaperSliderColors()
                )
            }
        }

        // 字号缩放滑块（0.75f..1.5f）
        val clampedFontScale = bubble.fontScale.coerceIn(0.75f, 1.5f)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = String.format(Locale.US, "字号缩放：%.2fx", clampedFontScale),
                color = HuangguoColors.TextMuted,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold
            )
            Slider(
                value = clampedFontScale,
                onValueChange = { onUpdate(bubble.copy(fontScale = it.coerceIn(0.75f, 1.5f))) },
                valueRange = 0.75f..1.5f,
                colors = warmPaperSliderColors()
            )
        }

        // 尾针方向预设胶囊（无尾针 / 左下 / 中下 / 右下 / 左中 / 右中）
        Text(
            text = "气泡尾针方向",
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            BUBBLE_TAIL_PRESETS.forEach { preset ->
                WarmSelectablePill(
                    label = preset.label,
                    selected = matchesTailPreset(bubble, preset),
                    onClick = {
                        onUpdate(
                            bubble.copy(
                                tailTowardX = preset.x,
                                tailTowardY = preset.y
                            )
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun warmPaperSliderColors() = SliderDefaults.colors(
    thumbColor = HuangguoColors.MangoGold,
    activeTrackColor = HuangguoColors.MangoGold,
    inactiveTrackColor = HuangguoColors.SandHigh
)

@Composable
private fun WarmSelectablePill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
        )
    }
}

@Composable
private fun warmPaperFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextMuted,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold,
    focusedContainerColor = HuangguoColors.ObsidianBg,
    unfocusedContainerColor = HuangguoColors.InsetSurface
)

private fun resolveComicImageModel(path: String): Any {
    val trimmed = path.trim()
    return if (
        trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true)
    ) {
        trimmed
    } else {
        File(trimmed)
    }
}
