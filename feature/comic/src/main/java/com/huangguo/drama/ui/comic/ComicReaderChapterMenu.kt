package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicReadingDirection
import com.huangguo.drama.ui.theme.HuangguoColors

internal enum class ReaderDialog {
    Cover, Draft, Proof, Fidelity, Works, Bible, Publication, Snapshots, Aspect, Layout, Insert, Omnibus, Rename, Delete
}

@Composable
internal fun ComicReaderChapterMenu(
    chapter: ComicChapter,
    isBusy: Boolean,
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
    onOpen: (ReaderDialog) -> Unit
) {
    var showExportMenu by remember { mutableStateOf(false) }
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
            DropdownMenuItem(text = { Text("封面与署名") }, enabled = !isBusy,
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Cover) })
            DropdownMenuItem(
                text = {
                    Text(
                        text = if (isRightToLeft) "阅读方向：右→左（切回左→右）" else "阅读方向：左→右（切为右→左）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                },
                enabled = !isBusy,
                onClick = {
                    showExportMenu = false
                    onToggleReadingDirection(
                        if (isRightToLeft) ComicReadingDirection.LTR else ComicReadingDirection.RTL
                    )
                }
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = "一键视觉质检并自愈",
                        color = HuangguoColors.MangoGold,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                },
                enabled = !isBusy && chapter.panels.isNotEmpty(),
                onClick = {
                    showExportMenu = false
                    onInspectChapterQuality(true, null)
                }
            )
            DropdownMenuItem(
                text = {
                    Text(
                        text = "仅画质体检（不重绘）",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                },
                enabled = !isBusy && chapter.panels.isNotEmpty(),
                onClick = {
                    showExportMenu = false
                    onInspectChapterQuality(false, null)
                }
            )
            DropdownMenuItem(text = { Text("分镜预审工作台 (选格渲染/拆分/合并)", color = HuangguoColors.MangoGold, fontWeight = FontWeight.Bold) },
                enabled = !isBusy && chapter.panels.isNotEmpty(),
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Draft) })
            DropdownMenuItem(text = { Text("整页校样与切条预览") },
                enabled = !isBusy && chapter.panels.isNotEmpty(),
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Proof) })
            DropdownMenuItem(text = { Text("原著对比与对白修复") },
                enabled = !isBusy,
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Fidelity) })
            DropdownMenuItem(text = { Text("作品架 · 全书计划与质检总览") },
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Works) })
            DropdownMenuItem(text = { Text("角色与场景视觉圣经") },
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Bible) })
            DropdownMenuItem(text = { Text("发布预检与多平台导出中心", color = HuangguoColors.MangoGold, fontWeight = FontWeight.SemiBold) },
                enabled = !isBusy && hasChapters,
                onClick = {
                    showExportMenu = false
                    onOpen(ReaderDialog.Publication)
                })
            DropdownMenuItem(
                text = {
                    if (historyFailed) Text("历史读取失败，点击重试", color = HuangguoColors.ErrorInk)
                    else Text("历史快照版本 (${snapshotCount ?: "…"})")
                },
                enabled = !isBusy && (historyFailed || snapshotCount != null),
                onClick = {
                    if (historyFailed) onRetryHistory()
                    else if (snapshotCount != null) {
                        showExportMenu = false
                        onOpen(ReaderDialog.Snapshots)
                    }
                })
            DropdownMenuItem(text = { Text("统一切换本话分格画幅") },
                enabled = !isBusy && chapter.panels.isNotEmpty(),
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Aspect) })
            if (chapter.format == ComicFormat.MANGA_PAGE && chapter.pages.isNotEmpty()) {
                DropdownMenuItem(text = { Text("当前页高级版式（跨页/无边框/留白）") },
                    enabled = !isBusy,
                    onClick = { showExportMenu = false; onOpen(ReaderDialog.Layout) })
            }
            HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)
            DropdownMenuItem(text = { Text("插入新分格") }, enabled = !isBusy,
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Insert) })
            DropdownMenuItem(text = { Text("导出多话合集…") }, enabled = !isBusy && hasChapters,
                onClick = { showExportMenu = false; onOpen(ReaderDialog.Omnibus) })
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
                    onOpen(ReaderDialog.Rename)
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
                    onOpen(ReaderDialog.Delete)
                }
            )
        }
    }
}
