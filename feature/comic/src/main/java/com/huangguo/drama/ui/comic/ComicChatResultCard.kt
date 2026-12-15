package com.huangguo.drama.ui.comic

import com.huangguo.drama.comic.ComicQualityGate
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
    val previews = remember(model.previewImagePaths) {
        model.previewImagePaths
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_PREVIEW_IMAGES)
    }
    val isAllReady = model.panelCount > 0 && model.readyPanelCount >= model.panelCount &&
        model.qualityPassed != false && model.failedPanelCount == 0 && model.pendingReviewCount == 0
    val canOpenReader = model.chapterId.isNotBlank()
    val showShareButton = onShareComic != null && model.shareablePaths.isNotEmpty()
    val showMotionComicButton = onConvertToMotionComic != null
    val secondaryActionCount = listOf(
        onExportPdf != null,
        showShareButton,
        showMotionComicButton
    ).count { it }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, cardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 顶部：漫画标题 + 形态/画风暖沙胶囊 + 就绪进度 + 质检状态
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = displayTitle,
                color = HuangguoColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (model.formatLabel.isNotBlank()) {
                    ComicMetaCapsule(
                        text = model.formatLabel,
                        backgroundColor = HuangguoColors.SandContainer,
                        contentColor = HuangguoColors.TextSecondary
                    )
                }
                if (model.artStyleLabel.isNotBlank()) {
                    ComicMetaCapsule(
                        text = model.artStyleLabel,
                        backgroundColor = HuangguoColors.AccentSoftBg,
                        contentColor = HuangguoColors.MangoGold
                    )
                }
                if (model.panelCount > 0) {
                    ComicMetaCapsule(
                        text = "${model.readyPanelCount}/${model.panelCount} 格就绪",
                        backgroundColor = if (isAllReady) {
                            HuangguoColors.SuccessSoftBg
                        } else {
                            HuangguoColors.InsetSurface
                        },
                        contentColor = if (isAllReady) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.TextMuted
                        },
                        showCheckIcon = isAllReady
                    )
                }
                if (model.pendingReviewCount > 0) {
                    ComicMetaCapsule(text = "已留底图，待补检 ${model.pendingReviewCount} 格",
                        backgroundColor = HuangguoColors.WarningSoftBg, contentColor = HuangguoColors.WarningInk)
                }
                if (model.qualityScore != null) {
                    val isQualityPassed = model.qualityPassed == true && model.qualityScore >= ComicQualityGate.DEFAULT_PASS_THRESHOLD &&
                        model.failedPanelCount == 0 && model.pendingReviewCount == 0 &&
                        model.localOnlyCount == 0 && model.visionErrorCount == 0 && model.uncheckedCount == 0
                    val qualityText = if (isQualityPassed && model.retainedVisualCount > 0) {
                        "沿用视觉评分 ${model.qualityScore}分"
                    } else if (isQualityPassed) {
                        "视觉通过 ${model.qualityScore}分 ✓"
                    } else if (model.visionErrorCount > 0) {
                        "待视觉复核 ${model.visionErrorCount}格"
                    } else if (model.uncheckedCount > 0) {
                        "未完成质检 ${model.uncheckedCount}格"
                    } else if (model.localOnlyCount > 0 && model.failedPanelCount == 0) {
                        "仅本地检查 ${model.localOnlyCount}格"
                    } else if (model.failedPanelCount > 0) {
                        "质检待修 ${model.failedPanelCount}格"
                    } else {
                        "质检 ${model.qualityScore}分"
                    }
                    ComicMetaCapsule(
                        text = qualityText,
                        backgroundColor = if (isQualityPassed) {
                            HuangguoColors.SuccessSoftBg
                        } else {
                            HuangguoColors.WarningSoftBg
                        },
                        contentColor = if (isQualityPassed) {
                            HuangguoColors.EmeraldDone
                        } else {
                            HuangguoColors.WarningInk
                        }
                    )
                }
                if (model.exportedPdfPath.isNotBlank()) {
                    ComicMetaCapsule(
                        text = "PDF 已生成",
                        backgroundColor = HuangguoColors.SuccessSoftBg,
                        contentColor = HuangguoColors.EmeraldDone,
                        showCheckIcon = true
                    )
                }
                if (model.exportedCbzPath.isNotBlank()) {
                    ComicMetaCapsule(
                        text = "CBZ 已生成",
                        backgroundColor = HuangguoColors.SuccessSoftBg,
                        contentColor = HuangguoColors.EmeraldDone,
                        showCheckIcon = true
                    )
                }
            }
        }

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
                // 当不足 4 张且超过 1 张时保持均衡视觉比例，单张或 2-3 张均自然铺展
            }
        }

        // 底部：陶土棕主按钮「打开阅读器」+ 可选次按钮「导出 PDF」「分享」「转动态漫」
        if (model.isOmnibus) {
            Text("${model.omnibusChapterIds.size} 话 · ${model.pageCount} 页", color = HuangguoColors.TextSecondary)
            if (showShareButton) {
                ComicSecondaryActionButton(text = "分享合集 PDF / CBZ", enabled = true,
                    onClick = { onShareComic?.invoke("", model.shareablePaths) })
            }
        } else if (secondaryActionCount <= 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OpenReaderPrimaryButton(
                    enabled = canOpenReader,
                    onClick = { onOpenReader(model.chapterId) },
                    modifier = Modifier.weight(1f)
                )
                if (onExportPdf != null) {
                    ComicSecondaryActionButton(
                        text = "导出 PDF",
                        enabled = canOpenReader,
                        onClick = { onExportPdf(model.chapterId) }
                    )
                }
                if (showShareButton) {
                    ComicSecondaryActionButton(
                        text = "分享",
                        enabled = model.shareablePaths.isNotEmpty(),
                        onClick = { onShareComic?.invoke(model.chapterId, model.shareablePaths) }
                    )
                }
                if (showMotionComicButton) {
                    ComicSecondaryActionButton(
                        text = "转动态漫",
                        enabled = canOpenReader,
                        highlighted = true,
                        onClick = { onConvertToMotionComic?.invoke(model.chapterId) }
                    )
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OpenReaderPrimaryButton(
                    enabled = canOpenReader,
                    onClick = { onOpenReader(model.chapterId) },
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (onExportPdf != null) {
                        ComicSecondaryActionButton(
                            text = "导出 PDF",
                            enabled = canOpenReader,
                            onClick = { onExportPdf(model.chapterId) }
                        )
                    }
                    if (showShareButton) {
                        ComicSecondaryActionButton(
                            text = "分享",
                            enabled = model.shareablePaths.isNotEmpty(),
                            onClick = { onShareComic?.invoke(model.chapterId, model.shareablePaths) }
                        )
                    }
                    if (showMotionComicButton) {
                        ComicSecondaryActionButton(
                            text = "转动态漫",
                            enabled = canOpenReader,
                            highlighted = true,
                            onClick = { onConvertToMotionComic?.invoke(model.chapterId) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OpenReaderPrimaryButton(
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
            text = "打开阅读器",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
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
    onClick: () -> Unit,
    highlighted: Boolean = false
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (highlighted) {
                HuangguoColors.MangoGold.copy(alpha = 0.28f)
            } else {
                HuangguoColors.BorderSubtle
            }
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (highlighted) {
                HuangguoColors.AccentSoftBg
            } else {
                HuangguoColors.SurfaceCard
            },
            contentColor = if (highlighted) {
                HuangguoColors.MangoGold
            } else {
                HuangguoColors.TextPrimary
            },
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

@Composable
private fun ComicMetaCapsule(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    showCheckIcon: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(backgroundColor)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        if (showCheckIcon) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(11.dp)
            )
        }
        Text(
            text = text,
            color = contentColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
