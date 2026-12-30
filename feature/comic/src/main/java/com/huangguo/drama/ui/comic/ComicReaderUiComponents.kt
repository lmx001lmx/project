package com.huangguo.drama.ui.comic

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.ui.unit.sp
import com.huangguo.drama.comic.ComicBubbleAnchor
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicChapterSummary
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import com.huangguo.drama.comic.needsVisionReview

@Composable
internal fun BubblePreviewOverlay(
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
        ComicBubbleAnchor.GUTTER_TOP,
        ComicBubbleAnchor.BORDER_OVERLAP_TOP -> Alignment.TopCenter
        ComicBubbleAnchor.GUTTER_BOTTOM,
        ComicBubbleAnchor.BORDER_OVERLAP_BOTTOM -> Alignment.BottomCenter
        ComicBubbleAnchor.CUSTOM -> object : Alignment {
            override fun align(size: IntSize, space: IntSize, layoutDirection: LayoutDirection): IntOffset {
                fun center(fraction: Float, extent: Int, length: Int) =
                    (fraction.coerceIn(0.05f, 0.95f) * extent - length / 2f).roundToInt()
                        .coerceIn(0, (extent - length).coerceAtLeast(0))
                return IntOffset(center(bubble.normalizedX, space.width, size.width),
                    center(bubble.normalizedY, space.height, size.height))
            }
        }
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

    val customModifier = if (bubble.anchor == ComicBubbleAnchor.CUSTOM) Modifier else Modifier.padding(10.dp)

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
internal fun warmPaperSliderColors() = SliderDefaults.colors(
    thumbColor = HuangguoColors.MangoGold,
    activeTrackColor = HuangguoColors.MangoGold,
    inactiveTrackColor = HuangguoColors.SandHigh
)

@Composable
internal fun WarmSelectablePill(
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
internal fun warmPaperFieldColors() = OutlinedTextFieldDefaults.colors(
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
@Composable
internal fun PanelQualityBadge(
    panel: ComicPanel,
    modifier: Modifier = Modifier
) {
    val badge = when (panel.qualityStatus) {
        ComicQualityStatus.VISION_PASSED -> if (panel.needsVisionReview()) Triple(HuangguoColors.WarningInk, Color.White, "待复核 ${panel.qualityScore}")
            else Triple(HuangguoColors.EmeraldDone, Color.White, "✓ ${panel.qualityScore}")
        ComicQualityStatus.VISION_FAILED -> Triple(HuangguoColors.CrimsonHot, Color.White, "待修 ${panel.qualityScore}")
        ComicQualityStatus.VISION_ERROR -> Triple(HuangguoColors.WarningInk, Color.White, "质检异常")
        ComicQualityStatus.LOCAL_ONLY -> Triple(HuangguoColors.SandContainer, HuangguoColors.TextPrimary, "本地 ${panel.qualityScore}")
        ComicQualityStatus.NOT_CHECKED -> null
    } ?: return
    val (bg, fg, label) = badge
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg.copy(alpha = 0.92f))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
@Composable
internal fun ChapterNavigationFooterBar(
    previousChapter: ComicChapterSummary?,
    nextChapter: ComicChapterSummary?,
    onSelectChapter: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (previousChapter != null) {
            OutlinedButton(
                onClick = { onSelectChapter(previousChapter.id) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = HuangguoColors.SurfaceCard,
                    contentColor = HuangguoColors.TextPrimary
                )
            ) {
                Text(
                    text = "← 上一话：第${previousChapter.chapterNumber}话",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (nextChapter != null) {
            Button(
                onClick = { onSelectChapter(nextChapter.id) },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = "下一话：第${nextChapter.chapterNumber}话 →",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
internal fun resolveComicImageModel(path: String): Any {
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

@Composable
internal fun ComicAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    showRetryAction: Boolean = true
) {
    val context = LocalContext.current
    var retryNonce by remember(model) { mutableIntStateOf(0) }
    var loadFailed by remember(model, retryNonce) { mutableStateOf(false) }
    val requestModel = remember(model, retryNonce, context) {
        if (retryNonce == 0) {
            model
        } else {
            when (model) {
                is ImageRequest -> model.newBuilder()
                    .memoryCacheKey("retry_${retryNonce}_${model.memoryCacheKey ?: model.data}")
                    .build()
                else -> ImageRequest.Builder(context)
                    .data(model)
                    .memoryCacheKey("retry_${retryNonce}_$model")
                    .build()
            }
        }
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        AsyncImage(
            model = requestModel,
            contentDescription = contentDescription,
            alignment = alignment,
            contentScale = contentScale,
            onState = { state ->
                loadFailed = state is AsyncImagePainter.State.Error
            },
            modifier = Modifier.fillMaxSize()
        )
        if (loadFailed) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(HuangguoColors.SandContainer.copy(alpha = 0.92f))
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "图片加载失败",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (showRetryAction) {
                    Text(
                        text = "点此重试",
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(HuangguoColors.SurfaceCard)
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                            .clickable { retryNonce++ }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}
