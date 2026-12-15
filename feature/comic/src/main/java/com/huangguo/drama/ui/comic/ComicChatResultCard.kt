package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

/**
 * 暖纸书卷风格的对话流「漫画产物内联预览卡片」。
 *
 * 先呈现当前进度与下一步主操作，导出/分享/转动态漫等次级操作默认收起。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ComicChatResultCard(
    model: ComicChatCardModel,
    onOpenReader: (chapterId: String) -> Unit,
    onExportPdf: ((chapterId: String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenPanel: (ComicThumbnail) -> Unit = { onOpenReader(it.chapterId) },
    onShareComic: ((chapterId: String, paths: List<String>) -> Unit)? = null,
    onConvertToMotionComic: ((chapterId: String) -> Unit)? = null
) {
    val context = LocalContext.current
    val cardShape = RoundedCornerShape(16.dp)
    val displayTitle = remember(model.chapterNumber, model.title) {
        val baseTitle = model.title.ifBlank { "未命名漫画" }
        if (model.chapterNumber > 0 && !baseTitle.startsWith("第${model.chapterNumber}话")) {
            "第${model.chapterNumber}话 · $baseTitle"
        } else {
            baseTitle
        }
    }
    val metaLine = remember(model.formatLabel, model.artStyleLabel) {
        listOf(model.formatLabel.trim(), model.artStyleLabel.trim())
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    }
    val previews = remember(model.previewImagePaths) {
        model.previewImagePaths
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PREVIEW_IMAGES)
    }
    val presentation = remember(model) { buildComicChatResultPresentation(model) }
    val exportSummary = remember(model) { buildComicChatResultExportSummary(model) }
    var exportsExpanded by rememberSaveable(model.chapterId, model.isOmnibus) { mutableStateOf(false) }

    val canOpenReader = model.chapterId.isNotBlank()
    val showExportPdfAction = !model.isOmnibus && onExportPdf != null
    val showShareAction = onShareComic != null && model.shareablePaths.isNotEmpty()
    val showMotionComicAction = !model.isOmnibus && onConvertToMotionComic != null
    val hasExportActions = showExportPdfAction || showShareAction || showMotionComicAction

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, cardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 顶部：漫画标题 + 形态/画风一行辅助信息，避免状态胶囊堆叠
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(
                text = displayTitle,
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (metaLine.isNotBlank()) {
                Text(
                    text = metaLine,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 一眼可见的当前进度、下一步与主操作
        ComicStatusHero(
            presentation = presentation,
            onPrimaryClick = { onOpenReader(model.chapterId) }
        )

        // 中间：最多 4 张横向圆角缩略图，点击直达对应分格
        if (previews.isNotEmpty()) {
            val thumbShape = RoundedCornerShape(10.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                previews.forEachIndexed { index, path ->
                    val imageModel = remember(path) { resolveChatCardImageModel(path) }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(0.75f)
                            .clip(thumbShape)
                            .background(HuangguoColors.InsetSurface)
                            .border(1.dp, HuangguoColors.BorderSubtle, thumbShape)
                            .clickable(enabled = canOpenReader) {
                                val target = model.thumbnails.firstOrNull { it.path == path }
                                if (target == null) onOpenReader(model.chapterId) else onOpenPanel(target)
                            }
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(imageModel)
                                .crossfade(true)
                                .build(),
                            contentDescription = "漫画预览图 ${index + 1}",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
            }
        }

        // 底部：次级导出操作默认收起，减少主操作区按钮堆叠
        if (hasExportActions) {
            val exportShape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(exportShape)
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, exportShape)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { exportsExpanded = !exportsExpanded }
                        .padding(horizontal = 11.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = if (model.isOmnibus) "导出与分享" else "导出与更多",
                            color = HuangguoColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val subtitle = exportSummary.ifBlank {
                            if (model.isOmnibus) "按需分享合集" else "按需导出 PDF、分享或转动态漫"
                        }
                        Text(
                            text = subtitle,
                            color = HuangguoColors.TextMuted,
                            fontSize = 11.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (exportsExpanded) "收起" else "展开",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                    Icon(
                        imageVector = if (exportsExpanded) {
                            Icons.Rounded.KeyboardArrowUp
                        } else {
                            Icons.Rounded.KeyboardArrowDown
                        },
                        contentDescription = if (exportsExpanded) "收起导出操作" else "展开导出操作",
                        tint = HuangguoColors.TextMuted,
                        modifier = Modifier.size(17.dp)
                    )
                }
                if (exportsExpanded) {
                    HorizontalDivider(color = HuangguoColors.BorderSubtle)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showExportPdfAction) {
                            ComicSecondaryActionButton(
                                text = "导出 PDF",
                                enabled = canOpenReader,
                                onClick = { onExportPdf?.invoke(model.chapterId) }
                            )
                        }
                        if (showShareAction) {
                            ComicSecondaryActionButton(
                                text = if (model.isOmnibus) "分享合集 PDF / CBZ" else "分享",
                                enabled = model.shareablePaths.isNotEmpty(),
                                onClick = {
                                    onShareComic?.invoke(
                                        if (model.isOmnibus) "" else model.chapterId,
                                        model.shareablePaths
                                    )
                                }
                            )
                        }
                        if (showMotionComicAction) {
                            ComicSecondaryActionButton(
                                text = "转动态漫",
                                enabled = canOpenReader,
                                onClick = { onConvertToMotionComic?.invoke(model.chapterId) }
                            )
                        }
                    }
                }
            }
        } else if (exportSummary.isNotBlank()) {
            Text(
                text = exportSummary,
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.padding(horizontal = 2.dp)
            )
        }
    }
}

@Composable
private fun ComicStatusHero(
    presentation: ComicChatResultPresentation,
    onPrimaryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val heroBackground = when (presentation.stage) {
        ComicChatResultStage.Ready -> HuangguoColors.SuccessSoftBg
        ComicChatResultStage.NeedsReview -> HuangguoColors.WarningSoftBg
        ComicChatResultStage.InProgress -> HuangguoColors.InsetSurface
    }
    val accentColor = when (presentation.stage) {
        ComicChatResultStage.Ready -> HuangguoColors.EmeraldDone
        ComicChatResultStage.NeedsReview -> HuangguoColors.WarningInk
        ComicChatResultStage.InProgress -> HuangguoColors.MangoGold
    }
    val statusIcon = when (presentation.stage) {
        ComicChatResultStage.Ready -> Icons.Rounded.CheckCircle
        ComicChatResultStage.NeedsReview -> Icons.Rounded.Warning
        ComicChatResultStage.InProgress -> Icons.Rounded.Edit
    }
    val heroShape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(heroShape)
            .background(heroBackground)
            .border(1.dp, HuangguoColors.BorderSubtle, heroShape)
            .padding(horizontal = 11.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = presentation.statusLabel,
                color = accentColor,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = presentation.progressLabel,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            text = presentation.nextStepLabel,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium
        )
        if (presentation.qualityNote.isNotBlank()) {
            Text(
                text = presentation.qualityNote,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
        if (presentation.showPrimaryAction) {
            ComicPrimaryActionButton(
                text = presentation.primaryActionLabel,
                enabled = presentation.primaryEnabled,
                onClick = onPrimaryClick,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ComicPrimaryActionButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = HuangguoColors.MangoGold,
            contentColor = Color.White,
            disabledContainerColor = HuangguoColors.SandContainer,
            disabledContentColor = HuangguoColors.TextMuted
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
        modifier = modifier
    ) {
        Text(
            text = text,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun ComicSecondaryActionButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(width = 1.dp, color = HuangguoColors.BorderSubtle),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = HuangguoColors.SurfaceCard,
            contentColor = HuangguoColors.TextPrimary,
            disabledContentColor = HuangguoColors.TextMuted
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
    ) {
        Text(
            text = text,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

private fun resolveChatCardImageModel(path: String): Any {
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
