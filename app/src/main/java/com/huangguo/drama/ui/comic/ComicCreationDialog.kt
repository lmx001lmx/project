package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.comic.ComicArtStyle
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.ui.theme.HuangguoColors

/**
 * 「小说生成漫画」创建配置弹窗（暖纸书卷风格）：
 * 1. 选择章节（横向可选芯片）
 * 2. 选择漫画形态（竖屏条漫 / 传统页漫 二选一卡片）
 * 3. 选择漫画画风（2 列暖纸卡片网格）
 * 4. 确认生成按钮
 */
@Composable
fun ComicCreationDialog(
    projectTitle: String,
    availableChapterNumbers: List<Int>,
    onDismiss: () -> Unit,
    onConfirm: (chapterNumber: Int, format: ComicFormat, artStyle: ComicArtStyle) -> Unit
) {
    val chapterOptions = remember(availableChapterNumbers) {
        availableChapterNumbers.distinct().sorted().ifEmpty { listOf(1) }
    }
    var selectedChapter by remember(chapterOptions) { mutableIntStateOf(chapterOptions.first()) }
    var selectedFormat by remember { mutableStateOf(ComicFormat.WEBTOON_STRIP) }
    var selectedStyle by remember { mutableStateOf(ComicArtStyle.entries.first()) }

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
                // 顶栏标题
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(HuangguoColors.AccentSoftBg)
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "小说生成漫画",
                                color = HuangguoColors.MangoGold,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Text(
                            text = projectTitle.ifBlank { "新建漫画章节" },
                            color = HuangguoColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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

                // 中间配置滚动区
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 500.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // 1. 选择章节（横向可选芯片）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "1",
                            title = "选择章节",
                            hint = "共 ${chapterOptions.size} 章可选"
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(chapterOptions, key = { it }) { chapterNum ->
                                val selected = chapterNum == selectedChapter
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (selected) HuangguoColors.MangoGold else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = 1.dp,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(999.dp)
                                        )
                                        .clickable { selectedChapter = chapterNum }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "第 $chapterNum 章",
                                        color = if (selected) Color.White else HuangguoColors.TextPrimary,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                    }

                    // 2. 漫画形态（竖屏条漫 / 传统页漫 二选一卡片）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "2",
                            title = "漫画形态",
                            hint = "生成后仍可在阅读器内切换"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            listOf(ComicFormat.WEBTOON_STRIP, ComicFormat.MANGA_PAGE).forEach { format ->
                                val selected = format == selectedFormat
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
                                        .border(
                                            width = if (selected) 1.5.dp else 1.dp,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                            shape = RoundedCornerShape(16.dp)
                                        )
                                        .clickable { selectedFormat = format }
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = format.label,
                                            color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "已选中",
                                                tint = HuangguoColors.MangoGold,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = format.subtitle,
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // 3. 漫画画风（2 列暖纸卡片网格）
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SectionHeading(
                            step = "3",
                            title = "漫画画风",
                            hint = "${ComicArtStyle.entries.size} 种内置风格"
                        )
                        val styleRows = remember { ComicArtStyle.entries.chunked(2) }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            styleRows.forEach { rowStyles ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    rowStyles.forEach { style ->
                                        ArtStyleGridCard(
                                            style = style,
                                            selected = style == selectedStyle,
                                            onClick = { selectedStyle = style },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowStyles.size == 1) {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = HuangguoColors.BorderSubtle, thickness = 1.dp)

                // 4. 底部确认生成操作条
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
                        onClick = { onConfirm(selectedChapter, selectedFormat, selectedStyle) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HuangguoColors.MangoGold,
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(vertical = 11.dp)
                    ) {
                        Text(
                            text = "确认生成第 $selectedChapter 章漫画",
                            fontSize = 13.5.sp,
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

@Composable
private fun SectionHeading(
    step: String,
    title: String,
    hint: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(HuangguoColors.SandContainer),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = step,
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = title,
            color = HuangguoColors.TextPrimary,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = hint,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp
        )
    }
}

@Composable
private fun ArtStyleGridCard(
    style: ComicArtStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                shape = RoundedCornerShape(14.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = style.label,
                color = if (selected) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (style.isMonochrome) HuangguoColors.SandContainer else HuangguoColors.SuccessSoftBg)
                    .padding(horizontal = 6.dp, vertical = 1.dp)
            ) {
                Text(
                    text = if (style.isMonochrome) "黑白" else "全彩",
                    color = if (style.isMonochrome) HuangguoColors.TextSecondary else HuangguoColors.EmeraldDone,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = style.subtitle,
            color = HuangguoColors.TextMuted,
            fontSize = 11.5.sp,
            lineHeight = 15.5.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
