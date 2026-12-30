package com.huangguo.drama.ui.comic

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 作品库话次卡片：正常模式点按进入阅读，右侧保留单话「审分镜 / 导出本话」；
 * 多选模式下整卡切换选中态，状态、进度与版本信息保持可扫读。
 */
@Composable
internal fun ComicWorksChapterCard(
    chapter: ComicChapter,
    snapshot: ComicWorksChapterSnapshot,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onToggleSelection: () -> Unit,
    onOpenWorkbench: () -> Unit,
    onExportSingle: () -> Unit
) {
    val shape = RoundedCornerShape(16.dp)
    val isSelected = selectionMode && selected
    val containerColor = if (isSelected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard
    val borderColor = if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor)
            .border(if (isSelected) 1.5.dp else 1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggleSelection() },
                colors = CheckboxDefaults.colors(checkedColor = HuangguoColors.MangoGold)
            )
        }
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface),
            contentAlignment = Alignment.Center
        ) {
            if (snapshot.thumbnailPath.isNotBlank()) {
                ComicAsyncImage(
                    model = resolveComicImageModel(snapshot.thumbnailPath),
                    contentDescription = chapter.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text(
                    text = if (snapshot.totalPanels > 0) "${snapshot.totalPanels}格" else "待建",
                    fontSize = 11.sp,
                    color = HuangguoColors.TextMuted
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (chapter.isPrimaryEdition) {
                    Icon(
                        Icons.Rounded.Star,
                        contentDescription = "主版本",
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = "第 ${chapter.chapterNumber} 话 · ${chapter.title}",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(snapshot.stage.softBackground)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = snapshot.stage.label,
                        color = snapshot.stage.accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
                Text(
                    text = snapshot.progressSummary(),
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            LinearProgressIndicator(
                progress = { snapshot.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.5.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = snapshot.stage.accent,
                trackColor = HuangguoColors.SandContainer
            )
            val metaLine = buildString {
                append("${chapter.artStyle.label} · ${chapter.format.label}")
                if (chapter.editionLabel.isNotBlank()) append(" · ${chapter.editionLabel}")
                if (chapter.isPrimaryEdition) append(" · 主稿")
                if (snapshot.versionCount > 1) append(" · 共 ${snapshot.versionCount} 个版本")
            }
            Text(
                text = metaLine,
                color = HuangguoColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (selectionMode) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(HuangguoColors.MangoGold)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                ) {
                    Text("已选", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ComicWorksCompactAction(
                    text = "审分镜",
                    onClick = onOpenWorkbench,
                    borderColor = HuangguoColors.DecisionStroke
                )
                ComicWorksCompactAction(
                    text = "导出本话",
                    onClick = onExportSingle,
                    textColor = HuangguoColors.TextSecondary,
                    borderColor = HuangguoColors.BorderSubtle
                )
            }
        }
    }
}
