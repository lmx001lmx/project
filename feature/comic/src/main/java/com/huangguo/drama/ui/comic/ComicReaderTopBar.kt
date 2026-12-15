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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
    studioCallbacks: ComicStudioCallbacks,
    isImmersive: Boolean,
    readyCount: Int?,
    isCurrentPageBookmarked: Boolean,
    activePageIndex: Int,
    hasUndo: Boolean,
    hasRedo: Boolean,
    menu: @Composable () -> Unit
) {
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

                // 右侧：撤销 / 重做（如有历史快照）与条漫/页漫切换
                if (hasUndo || hasRedo) {
                    if (hasUndo) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable(enabled = !isBusy) { studioCallbacks.onUndo() }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("撤销", fontSize = 11.sp, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (hasRedo) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.SandContainer)
                                .clickable(enabled = !isBusy) { studioCallbacks.onRedo() }
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Text("重做", fontSize = 11.sp, color = HuangguoColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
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

                menu()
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
