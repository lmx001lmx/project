package com.huangguo.drama.ui.comic

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.ui.theme.HuangguoColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ComicReaderTopBar(
    chapter: ComicChapter,
    chapters: List<ComicChapterSummary>,
    isBusy: Boolean,
    statusMessage: String,
    onBack: () -> Unit,
    onSelectChapter: (String) -> Unit,
    onToggleFormat: (ComicFormat) -> Unit,
    onToggleBookmark: (pageIndex: Int) -> Unit,
    onCancelBusy: () -> Unit,
    isImmersive: Boolean,
    readyCount: Int?,
    isCurrentPageBookmarked: Boolean,
    activePageIndex: Int,
    onOpenStoryboard: () -> Unit,
    differenceCount: Int?,
    onOpenDifferences: () -> Unit,
    onOpenRepairs: () -> Unit,
    onOpenWorks: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenMore: () -> Unit,
    onRenderMissingPanels: () -> Unit
) {
    val panelCount = chapter.panels.size
    val missingCount = readyCount?.let { (panelCount - it).coerceAtLeast(0) }
    val readyComplete = readyCount != null && panelCount > 0 && readyCount >= panelCount
    val readyLabel = when {
        readyCount == null -> "检查分格中"
        panelCount == 0 -> "暂无分格"
        readyComplete -> "全部就绪 $readyCount/$panelCount"
        else -> "就绪 $readyCount/$panelCount 格"
    }
    val readyBackground = when {
        readyComplete -> HuangguoColors.SuccessSoftBg
        readyCount == null || panelCount == 0 -> HuangguoColors.SandContainer
        else -> HuangguoColors.AccentSoftBg
    }
    val readyColor = when {
        readyComplete -> HuangguoColors.EmeraldDone
        readyCount == null || panelCount == 0 -> HuangguoColors.TextMuted
        else -> HuangguoColors.MangoGold
    }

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
                    .padding(horizontal = 12.dp, vertical = 8.dp),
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

                // 中间：章节标题、画风与就绪进度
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
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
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
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(readyBackground)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = readyLabel,
                                color = readyColor,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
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

                // 作品入口：直达作品架（全书计划、质检、版本与发布）
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SandContainer)
                        .clickable(onClick = onOpenWorks)
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                ) {
                    Text(
                        text = "作品架",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }

                // 更多：打开分类章节中心（阅读 / 分镜 / 编辑 / 作品 / 导出）
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SandContainer)
                        .clickable(onClick = onOpenMore),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多管理与设置",
                        tint = HuangguoColors.TextPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 工作流快捷条：分镜预审、继续出图、导出与阅读形态切换
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                maxItemsInEachRow = 5
            ) {
                ReaderActionPill(
                    label = "分镜预审",
                    enabled = !isBusy && panelCount > 0,
                    filled = false,
                    onClick = onOpenStoryboard
                )
                ReaderActionPill(
                    label = "待修 ${chapter.repairNotes.size}", enabled = true,
                    filled = chapter.repairNotes.isNotEmpty(), onClick = onOpenRepairs
                )
                if (differenceCount != null) ReaderActionPill("分镜差异 $differenceCount", true, differenceCount > 0, onOpenDifferences)
                if (missingCount != null && missingCount > 0) {
                    ReaderActionPill(
                        label = "继续出图 $missingCount 格",
                        enabled = !isBusy,
                        filled = true,
                        onClick = onRenderMissingPanels
                    )
                }
                ReaderActionPill(
                    label = "导出",
                    enabled = true,
                    filled = false,
                    secondary = true,
                    onClick = onOpenExport
                )
                Spacer(modifier = Modifier.weight(1f))

                val formatMenu = remember(chapter.id, chapter.format, isBusy) { mutableStateOf(false) }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.SurfaceCard)
                        .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(999.dp))
                        .clickable(enabled = !isBusy) { formatMenu.value = true }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = chapter.format.label + " ▾",
                        color = HuangguoColors.MangoGold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    DropdownMenu(expanded = formatMenu.value, onDismissRequest = { formatMenu.value = false }) {
                        ComicFormat.entries.forEach { format ->
                            DropdownMenuItem(
                                text = { Text(format.label) },
                                enabled = format != chapter.format && !isBusy,
                                onClick = {
                                    formatMenu.value = false
                                    onToggleFormat(format)
                                }
                            )
                        }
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

            // 多话横向切换条（话次入口）
            if (chapters.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "话次",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp)
                    )
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(end = 12.dp),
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
            }

            HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
        }
    }
}
