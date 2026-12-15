package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors

internal enum class ReaderDialog {
    Cover, Draft, Proof, Fidelity, Works, Bible, Publication, Snapshots, Aspect, Layout, Insert, Omnibus, Rename, Delete
}

/**
 * 阅读器章节中心：按「导出 / 分镜与编辑 / 作品与发布 / 阅读与章节 / 高级设置与历史」分组收纳，
 * 高频的分镜预审与继续出图固定在顶部进度卡，发布、快照、画幅与版式等低频高级项默认收起。
 */
@Composable
internal fun ComicReaderChapterMenu(
    chapter: ComicChapter,
    isBusy: Boolean,
    readyCount: Int?,
    onRenderMissingPanels: () -> Unit,
    onExportStrips: () -> Unit,
    onExportPdf: () -> Unit,
    onExportCbz: () -> Unit,
    isRightToLeft: Boolean,
    onCreateNewChapter: () -> Unit,
    onShareChapter: () -> Unit,
    onConvertToMotionComic: () -> Unit,
    onToggleReadingDirection: (ComicReadingDirection) -> Unit,
    onInspectChapterQuality: (autoHeal: Boolean, panelId: String?) -> Unit,
    hasChapters: Boolean,
    snapshotCount: Int?,
    historyFailed: Boolean,
    onRetryHistory: () -> Unit,
    hasUndo: Boolean,
    hasRedo: Boolean,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onDismiss: () -> Unit,
    onOpen: (ReaderDialog) -> Unit
) {
    var editExpanded by remember { mutableStateOf(true) }
    var worksExpanded by remember { mutableStateOf(false) }
    var readingExpanded by remember { mutableStateOf(false) }
    var advancedExpanded by remember { mutableStateOf(false) }

    val panelCount = chapter.panels.size
    val missingCount = readyCount?.let { (panelCount - it).coerceAtLeast(0) }
    val readyComplete = readyCount != null && panelCount > 0 && missingCount == 0
    val progressLabel = when {
        readyCount == null -> "正在检查分格就绪情况…"
        panelCount == 0 -> "本话尚无分格"
        readyComplete -> "全部就绪 · $readyCount/$panelCount 格"
        else -> "已就绪 $readyCount/$panelCount 格 · 还差 ${missingCount ?: 0} 格"
    }
    val nextStepHint = when {
        panelCount == 0 -> "暂无分格，可新建一话或先在分镜入口准备分镜"
        readyCount == null -> "稍候即可查看可继续出图的分格"
        readyComplete -> "下一步：审阅分镜细节，或直接导出成品"
        else -> "下一步：先审分镜，再继续出图补齐 ${missingCount ?: 0} 格"
    }
    val advancedSummary = when {
        historyFailed -> "历史快照读取失败 · 画幅与页面版式"
        snapshotCount != null -> "历史快照 ${snapshotCount} 份 · 画幅与页面版式"
        else -> "历史快照 · 画幅与页面版式"
    }

    StudioBottomSheet(onDismiss = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 700.dp),
            shape = RoundedCornerShape(24.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "第${chapter.chapterNumber}话 · 章节中心",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = chapter.title.ifBlank { "未命名漫画" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "阅读 · 分镜 · 编辑 · 作品 · 导出按用途分组",
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭章节中心",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 进度与下一步主操作始终位于最上方
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "本话进度",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = progressLabel,
                                color = HuangguoColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = nextStepHint,
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ReaderActionPill(
                                label = "分镜预审",
                                enabled = !isBusy && panelCount > 0,
                                filled = false,
                                onClick = { onOpen(ReaderDialog.Draft) }
                            )
                            if (missingCount != null && missingCount > 0) {
                                ReaderActionPill(
                                    label = "继续出图 $missingCount 格",
                                    enabled = !isBusy,
                                    filled = true,
                                    onClick = {
                                        onDismiss()
                                        onRenderMissingPanels()
                                    }
                                )
                            } else if (readyComplete) {
                                Text(
                                    text = "✓ 分格已就绪",
                                    color = HuangguoColors.EmeraldDone,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }

                    // 导出：集中一组并说明长图 / PDF / CBZ
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "导出",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "长图 · PDF · CBZ",
                                    color = HuangguoColors.MangoGold,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Text(
                                text = "成品导出集中在这里：长图适合手机条漫，PDF 适合打印与跨页，CBZ 兼容漫画阅读器。",
                                color = HuangguoColors.TextMuted,
                                fontSize = 11.5.sp,
                                lineHeight = 16.sp
                            )
                        }
                        ReaderMenuOption(
                            title = "导出长图（Webtoon）",
                            subtitle = "竖屏条漫拼接为一张长图，适合手机阅读与分享",
                            enabled = !isBusy,
                            exported = chapter.exportedStripPaths.isNotEmpty(),
                            onClick = {
                                onDismiss()
                                onExportStrips()
                            }
                        )
                        ReaderMenuOption(
                            title = "导出 PDF 漫画册",
                            subtitle = "分页排版，适合打印、跨页阅读与投稿",
                            enabled = !isBusy,
                            exported = chapter.exportedPdfPath.isNotBlank(),
                            onClick = {
                                onDismiss()
                                onExportPdf()
                            }
                        )
                        ReaderMenuOption(
                            title = "导出 CBZ 归档包",
                            subtitle = "标准漫画归档格式，兼容第三方漫画阅读器",
                            enabled = !isBusy,
                            exported = chapter.exportedCbzPath.isNotBlank(),
                            onClick = {
                                onDismiss()
                                onExportCbz()
                            }
                        )
                        ReaderMenuOption(
                            title = "导出多话合集…",
                            subtitle = "合并多话为 PDF / CBZ，可附封面与目录",
                            enabled = !isBusy && hasChapters,
                            onClick = { onOpen(ReaderDialog.Omnibus) }
                        )
                    }

                    // 分镜与编辑
                    ReaderMenuSectionHeader(
                        title = "分镜与编辑",
                        summary = "分镜预审 · 校样 · 原著对比 · 质检自愈 · 插入分格",
                        expanded = editExpanded,
                        onToggle = { editExpanded = !editExpanded }
                    )
                    if (editExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReaderMenuOption(
                                title = "分镜预审工作台",
                                subtitle = "选格渲染 / 拆分 / 合并，先审分镜再出图",
                                enabled = !isBusy && panelCount > 0,
                                accent = true,
                                onClick = { onOpen(ReaderDialog.Draft) }
                            )
                            ReaderMenuOption(
                                title = "整页校样与切条预览",
                                subtitle = "检查整页排版与切条效果",
                                enabled = !isBusy && panelCount > 0,
                                onClick = { onOpen(ReaderDialog.Proof) }
                            )
                            ReaderMenuOption(
                                title = "原著对比与对白修复",
                                subtitle = "对照原著片段，修订对白与分镜提示词",
                                enabled = !isBusy,
                                onClick = { onOpen(ReaderDialog.Fidelity) }
                            )
                            ReaderMenuOption(
                                title = "一键视觉质检并自愈",
                                subtitle = "逐格检查画面并按建议自动修复",
                                enabled = !isBusy && panelCount > 0,
                                accent = true,
                                onClick = {
                                    onDismiss()
                                    onInspectChapterQuality(true, null)
                                }
                            )
                            ReaderMenuOption(
                                title = "仅画质体检（不重绘）",
                                subtitle = "只检查并标记问题，不触发重绘",
                                enabled = !isBusy && panelCount > 0,
                                onClick = {
                                    onDismiss()
                                    onInspectChapterQuality(false, null)
                                }
                            )
                            ReaderMenuOption(
                                title = "插入新分格",
                                subtitle = "在当前话补充分镜格",
                                enabled = !isBusy,
                                onClick = { onOpen(ReaderDialog.Insert) }
                            )
                            if (hasUndo || hasRedo) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ReaderSecondaryButton(
                                        label = "撤销上一步",
                                        enabled = hasUndo && !isBusy,
                                        modifier = Modifier.weight(1f),
                                        onClick = onUndo
                                    )
                                    ReaderSecondaryButton(
                                        label = "重做",
                                        enabled = hasRedo && !isBusy,
                                        modifier = Modifier.weight(1f),
                                        onClick = onRedo
                                    )
                                }
                            }
                        }
                    }

                    // 作品与发布（低频，默认收起）
                    ReaderMenuSectionHeader(
                        title = "作品与发布",
                        summary = "作品架 · 发布预检 · 视觉圣经 · 封面署名 · 动态漫",
                        expanded = worksExpanded,
                        onToggle = { worksExpanded = !worksExpanded }
                    )
                    if (worksExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReaderMenuOption(
                                title = "作品架 · 全书计划与质检总览",
                                subtitle = "跨话管理、全书制片计划与项目质检报告",
                                onClick = { onOpen(ReaderDialog.Works) }
                            )
                            ReaderMenuOption(
                                title = "发布预检与多平台导出中心",
                                subtitle = "检查发布就绪度，生成多平台发行包",
                                enabled = !isBusy && hasChapters,
                                accent = true,
                                onClick = { onOpen(ReaderDialog.Publication) }
                            )
                            ReaderMenuOption(
                                title = "角色与场景视觉圣经",
                                subtitle = "统一角色与场景设定，保持跨格一致性",
                                onClick = { onOpen(ReaderDialog.Bible) }
                            )
                            ReaderMenuOption(
                                title = "封面与署名",
                                subtitle = "设置作品封面、作者署名与发行信息",
                                enabled = !isBusy,
                                onClick = { onOpen(ReaderDialog.Cover) }
                            )
                            ReaderMenuOption(
                                title = "转动态漫…",
                                subtitle = "把本话转为带运镜与配音的动态漫",
                                enabled = !isBusy,
                                onClick = {
                                    onDismiss()
                                    onConvertToMotionComic()
                                }
                            )
                        }
                    }

                    // 阅读与章节（默认收起，避免打散阅读主路径）
                    ReaderMenuSectionHeader(
                        title = "阅读与章节",
                        summary = "阅读方向 · 新建一话 · 重命名 · 分享 · 删除",
                        expanded = readingExpanded,
                        onToggle = { readingExpanded = !readingExpanded }
                    )
                    if (readingExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReaderMenuOption(
                                title = if (isRightToLeft) "阅读方向：右→左（切回左→右）" else "阅读方向：左→右（切为右→左）",
                                subtitle = "调整页漫翻页方向与竖排文字偏好",
                                enabled = !isBusy,
                                onClick = {
                                    onDismiss()
                                    onToggleReadingDirection(
                                        if (isRightToLeft) ComicReadingDirection.LTR else ComicReadingDirection.RTL
                                    )
                                }
                            )
                            ReaderMenuOption(
                                title = "+ 新建一话",
                                subtitle = "从小说章节创建新一话漫画或分镜",
                                enabled = !isBusy,
                                accent = true,
                                onClick = {
                                    onDismiss()
                                    onCreateNewChapter()
                                }
                            )
                            ReaderMenuOption(
                                title = "重命名本话",
                                subtitle = "修改章节标题",
                                enabled = !isBusy,
                                onClick = { onOpen(ReaderDialog.Rename) }
                            )
                            ReaderMenuOption(
                                title = "分享本话",
                                subtitle = "分享当前话已导出的成品",
                                onClick = {
                                    onDismiss()
                                    onShareChapter()
                                }
                            )
                            ReaderMenuOption(
                                title = "删除本话",
                                subtitle = "永久删除本话及其分格与已导出文件",
                                enabled = !isBusy,
                                danger = true,
                                onClick = { onOpen(ReaderDialog.Delete) }
                            )
                        }
                    }

                    // 高级设置与历史（默认收起）
                    ReaderMenuSectionHeader(
                        title = "高级设置与历史",
                        summary = advancedSummary,
                        expanded = advancedExpanded,
                        summaryError = historyFailed,
                        onToggle = { advancedExpanded = !advancedExpanded }
                    )
                    if (advancedExpanded) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReaderMenuOption(
                                title = if (historyFailed) "历史读取失败，点击重试" else "历史快照版本 (${snapshotCount ?: "…"})",
                                subtitle = if (historyFailed) {
                                    "重新读取本话历史版本后才可选择恢复"
                                } else {
                                    "恢复到此前自动备份的对白、画幅或拆格版本"
                                },
                                enabled = !isBusy && (historyFailed || snapshotCount != null),
                                danger = historyFailed,
                                onClick = {
                                    if (historyFailed) {
                                        onRetryHistory()
                                    } else if (snapshotCount != null) {
                                        onOpen(ReaderDialog.Snapshots)
                                    }
                                }
                            )
                            ReaderMenuOption(
                                title = "统一切换本话分格画幅",
                                subtitle = "统一调整本话所有分格的宽高比",
                                enabled = !isBusy && panelCount > 0,
                                onClick = { onOpen(ReaderDialog.Aspect) }
                            )
                            if (chapter.format == ComicFormat.MANGA_PAGE && chapter.pages.isNotEmpty()) {
                                ReaderMenuOption(
                                    title = "当前页高级版式（跨页/无边框/留白）",
                                    subtitle = "调整跨页、无边框、全出血、分格间距与页边距",
                                    enabled = !isBusy,
                                    onClick = { onOpen(ReaderDialog.Layout) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReaderActionPill(
    label: String,
    enabled: Boolean,
    filled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    secondary: Boolean = false
) {
    val background = when {
        !enabled -> HuangguoColors.SandContainer
        filled -> HuangguoColors.MangoGold
        secondary -> HuangguoColors.SurfaceCard
        else -> HuangguoColors.AccentSoftBg
    }
    val contentColor = when {
        !enabled -> HuangguoColors.TextMuted
        filled -> Color.White
        secondary -> HuangguoColors.TextPrimary
        else -> HuangguoColors.MangoGold
    }
    val strokeColor = when {
        !enabled -> HuangguoColors.BorderSubtle
        filled -> HuangguoColors.MangoGold
        secondary -> HuangguoColors.BorderSubtle
        else -> HuangguoColors.DecisionStroke
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(background)
            .border(1.dp, strokeColor, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = contentColor,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ReaderMenuSectionHeader(
    title: String,
    summary: String,
    expanded: Boolean,
    summaryError: Boolean = false,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(
                width = 1.dp,
                color = if (expanded) HuangguoColors.DecisionStroke else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = summary,
                color = if (summaryError) HuangguoColors.ErrorInk else HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = if (expanded) "收起" else "展开",
            color = HuangguoColors.TextMuted,
            fontSize = 10.5.sp
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
            contentDescription = if (expanded) "收起$title" else "展开$title",
            tint = HuangguoColors.TextMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun ReaderMenuOption(
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    accent: Boolean = false,
    danger: Boolean = false,
    exported: Boolean = false,
    onClick: () -> Unit
) {
    val titleColor = when {
        !enabled -> HuangguoColors.TextMuted.copy(alpha = 0.65f)
        danger -> HuangguoColors.CrimsonHot
        accent -> HuangguoColors.MangoGold
        else -> HuangguoColors.TextPrimary
    }
    val containerColor = when {
        !enabled -> HuangguoColors.InsetSurface
        accent -> HuangguoColors.AccentSoftBg
        else -> HuangguoColors.SurfaceCard
    }
    val strokeColor = when {
        !enabled -> HuangguoColors.BorderSubtle
        accent -> HuangguoColors.DecisionStroke
        else -> HuangguoColors.BorderSubtle
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(containerColor)
            .border(1.dp, strokeColor, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                color = titleColor,
                fontSize = 13.sp,
                fontWeight = if (accent || danger) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }
        }
        if (exported) {
            ReaderExportedBadge()
        }
    }
}

@Composable
private fun ReaderExportedBadge() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.Check,
            contentDescription = "已导出",
            tint = HuangguoColors.EmeraldDone,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = "已导出",
            color = HuangguoColors.EmeraldDone,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ReaderSecondaryButton(
    label: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = if (enabled) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.6f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}
