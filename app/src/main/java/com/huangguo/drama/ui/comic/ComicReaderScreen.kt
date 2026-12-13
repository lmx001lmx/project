package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.util.UUID

/**
 * 「小说生成漫画」暖纸书卷沉浸阅读器：
 * 支持竖屏条漫（WEBTOON_STRIP）与传统页漫（MANGA_PAGE）双视图切换、
 * 多话横向切换、单格气泡 0 费用轻编辑与重绘，以及长图 / PDF / CBZ 导出。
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
    onUpdatePanelBubbles: (panelId: String, bubbles: List<ComicSpeechBubble>) -> Unit = { _, _ -> },
    onRegeneratePanel: (panelId: String, promptOverride: String?) -> Unit = { _, _ -> },
    onRenderMissingPanels: () -> Unit = {},
    onExportStrips: () -> Unit = {},
    onExportPdf: () -> Unit = {},
    onExportCbz: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var editingPanelId by remember(chapter.id) { mutableStateOf<String?>(null) }
    var showExportMenu by remember { mutableStateOf(false) }

    val readyCount = remember(chapter.panels) {
        chapter.panels.count { it.status == ComicPanelStatus.READY && it.imagePath.isNotBlank() }
    }
    val missingCount = remember(chapter.panels) {
        chapter.panels.count { it.imagePath.isBlank() || it.status == ComicPanelStatus.FAILED }
    }
    val editingPanel = remember(chapter.panels, editingPanelId) {
        editingPanelId?.let { targetId -> chapter.panels.firstOrNull { it.id == targetId } }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = HuangguoColors.ObsidianBg,
        topBar = {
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 左侧：暖沙「← 返回」胶囊
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.SandContainer)
                            .clickable(onClick = onBack)
                            .padding(horizontal = 12.dp, vertical = 7.dp),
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
                                text = "$readyCount/${chapter.panels.size} 格就绪",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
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

                    // 右侧：导出菜单（长图 / PDF / CBZ）
                    Box {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable(enabled = !isBusy) { showExportMenu = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "导出漫画",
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
                                    ExportMenuRow(
                                        title = "导出长图（Webtoon）",
                                        exported = chapter.exportedStripPaths.isNotEmpty()
                                    )
                                },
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
                                onClick = {
                                    showExportMenu = false
                                    onExportCbz()
                                }
                            )
                        }
                    }
                }

                // 状态进度条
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
                            overflow = TextOverflow.Ellipsis
                        )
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
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (chapter.format) {
                ComicFormat.WEBTOON_STRIP -> {
                    WebtoonStripReaderView(
                        panels = chapter.panels,
                        missingCount = missingCount,
                        isBusy = isBusy,
                        onPanelClick = { editingPanelId = it.id },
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
                        onPanelClick = { editingPanelId = it.id },
                        onRenderMissingPanels = onRenderMissingPanels
                    )
                }
            }
        }
    }

    if (editingPanel != null) {
        ComicPanelEditorDialog(
            panel = editingPanel,
            isBusy = isBusy,
            onDismiss = { editingPanelId = null },
            onSaveBubbles = { updatedBubbles ->
                onUpdatePanelBubbles(editingPanel.id, updatedBubbles)
                editingPanelId = null
            },
            onRegenerate = { promptOverride ->
                onRegeneratePanel(editingPanel.id, promptOverride)
                editingPanelId = null
            }
        )
    }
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
    panels: List<ComicPanel>,
    missingCount: Int,
    isBusy: Boolean,
    onPanelClick: (ComicPanel) -> Unit,
    onRenderMissingPanels: () -> Unit,
    onRegeneratePanel: (String) -> Unit
) {
    if (panels.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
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

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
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
                            text = "点击一键补全未出图分格，或轻点任意分格单独编辑气泡。",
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
                onClick = { onPanelClick(panel) },
                onRenderMissingPanels = onRenderMissingPanels,
                onRegenerateSingle = { onRegeneratePanel(panel.id) }
            )
        }

        item(key = "webtoon_bottom_spacer") {
            Spacer(modifier = Modifier.navigationBarsPadding().height(12.dp))
        }
    }
}

@Composable
private fun WebtoonPanelCard(
    panel: ComicPanel,
    isBusy: Boolean,
    onClick: () -> Unit,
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
            .clickable(onClick = onClick)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspectRatio)
                .background(HuangguoColors.InsetSurface)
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
        ComicBubbleType.SPEECH -> RoundedCornerShape(14.dp)
    }

    val (bgColor, borderColor, textColor) = when (bubble.type) {
        ComicBubbleType.SPEECH -> Triple(Color.White.copy(alpha = 0.94f), HuangguoColors.TextPrimary, HuangguoColors.TextPrimary)
        ComicBubbleType.SHOUT -> Triple(HuangguoColors.ErrorSoftBg.copy(alpha = 0.96f), HuangguoColors.CrimsonHot, HuangguoColors.CrimsonHot)
        ComicBubbleType.THOUGHT -> Triple(HuangguoColors.InsetSurface.copy(alpha = 0.93f), HuangguoColors.TextMuted, HuangguoColors.TextSecondary)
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
            Text(
                text = displayText,
                color = textColor,
                fontSize = (11.5f * bubble.fontScale.coerceIn(0.8f, 1.35f)).sp,
                lineHeight = (15f * bubble.fontScale.coerceIn(0.8f, 1.35f)).sp,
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
    onPanelClick: (ComicPanel) -> Unit,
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

    var currentPageIdx by rememberSaveable(chapterId) { mutableIntStateOf(0) }
    val safePageIdx = currentPageIdx.coerceIn(0, effectivePages.lastIndex)
    val currentPage = effectivePages[safePageIdx]
    val pagePanels = remember(currentPage, panelById) {
        currentPage.panelIds.mapNotNull { panelById[it] }
    }
    val renderedPagePath = currentPage.renderedPagePath
    val context = LocalContext.current

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (renderedPagePath.isNotBlank()) {
                // 已合成页漫整页图
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
                        .padding(6.dp)
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(resolveComicImageModel(renderedPagePath))
                            .crossfade(true)
                            .build(),
                        contentDescription = "第${safePageIdx + 1}页漫画",
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                    )
                }

                // 页下分格快捷气泡编辑条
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
                                    .clickable { onPanelClick(panel) }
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
                                    text = "编辑第 ${panel.panelIndex + 1} 格（${panel.bubbles.size} 气泡）",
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
                            text = "第 ${safePageIdx + 1} 页尚未合成排版",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "可先点选下方分格微调气泡，再一键合成页漫成品。",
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

                // 2 列分格预览网格
                val rows = pagePanels.chunked(2)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    rows.forEach { rowPanels ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            rowPanels.forEach { panel ->
                                MangaGridPreviewCell(
                                    panel = panel,
                                    onClick = { onPanelClick(panel) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (rowPanels.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 底部翻页与页码指示条
        HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.SurfaceCard)
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (safePageIdx > 0) HuangguoColors.SandContainer else HuangguoColors.InsetSurface)
                    .clickable(enabled = safePageIdx > 0) { currentPageIdx = safePageIdx - 1 }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                    contentDescription = "上一页",
                    tint = if (safePageIdx > 0) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "上一页",
                    color = if (safePageIdx > 0) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "第 ${safePageIdx + 1} / ${effectivePages.size} 页",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                if (effectivePages.size <= 12) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        effectivePages.indices.forEach { idx ->
                            Box(
                                modifier = Modifier
                                    .size(if (idx == safePageIdx) 7.dp else 5.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (idx == safePageIdx) HuangguoColors.MangoGold
                                        else HuangguoColors.SandHigh
                                    )
                            )
                        }
                    }
                }
            }

            val hasNext = safePageIdx < effectivePages.lastIndex
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (hasNext) HuangguoColors.SandContainer else HuangguoColors.InsetSurface)
                    .clickable(enabled = hasNext) { currentPageIdx = safePageIdx + 1 }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "下一页",
                    color = if (hasNext) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "下一页",
                    tint = if (hasNext) HuangguoColors.TextPrimary else HuangguoColors.TextMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun MangaGridPreviewCell(
    panel: ComicPanel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val imagePath = panel.imagePath

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.85f)
                .background(HuangguoColors.InsetSurface),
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
 * 单格气泡轻编辑弹窗：
 * 支持增删改当前分格的 ComicSpeechBubble（说话人、对白文本、气泡类型、停靠方位），
 * 提供「保存气泡（0 费用即时生效）」主按钮，以及可折叠的「微调画面提示词并重绘此格」区域。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicPanelEditorDialog(
    panel: ComicPanel,
    isBusy: Boolean = false,
    onDismiss: () -> Unit,
    onSaveBubbles: (List<ComicSpeechBubble>) -> Unit,
    onRegenerate: (promptOverride: String?) -> Unit
) {
    val editableBubbles = remember(panel.id, panel.bubbles) {
        mutableStateListOf<ComicSpeechBubble>().apply { addAll(panel.bubbles) }
    }
    var showPromptSection by remember(panel.id) { mutableStateOf(false) }
    var promptDraft by remember(panel.id, panel.visualPrompt) { mutableStateOf(panel.visualPrompt) }

    val presetAnchors = remember {
        ComicBubbleAnchor.entries.filter { it != ComicBubbleAnchor.CUSTOM }
    }

    Dialog(
        onDismissRequest = onDismiss,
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
                            text = "第 ${panel.panelIndex + 1} 格 · 气泡轻编辑",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "修改气泡不重新生图，0 费用即时生效",
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp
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

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 主体可滚动编辑区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 480.dp)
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
                                presetAnchors = presetAnchors,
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
                    TextButton(onClick = onDismiss) {
                        Text(
                            text = "取消",
                            color = HuangguoColors.TextSecondary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Button(
                        onClick = {
                            onSaveBubbles(editableBubbles.filter { it.text.isNotBlank() })
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = "保存气泡（0 费用即时生效）",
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
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BubbleEditorCard(
    index: Int,
    bubble: ComicSpeechBubble,
    presetAnchors: List<ComicBubbleAnchor>,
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

        // 停靠方位胶囊（左上 / 正上 / 右上 / 左下 / 正下 / 右下）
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
            presetAnchors.forEach { anchor ->
                val selected = bubble.anchor == anchor
                WarmSelectablePill(
                    label = anchor.label,
                    selected = selected,
                    onClick = {
                        onUpdate(
                            bubble.copy(
                                anchor = anchor,
                                normalizedX = anchor.defaultX,
                                normalizedY = anchor.defaultY
                            )
                        )
                    }
                )
            }
        }
    }
}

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
