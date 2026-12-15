package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 清爽浅色冷灰极简风格的工作台内嵌成片审片播放器组件。
 *
 * - 支持 16:9 横屏、21:9 宽银幕与 9:16 竖屏（竖屏限制最大高度 260.dp）；
 * - 本地成片存在且非空时，在 `runCatching` 保护下初始化 [ExoPlayer] 与 [PlayerView]，
 *   并在测试/降级环境下优雅切换为静态就绪预览卡片；
 * - 底部提供进度条拖动、`MM:SS / MM:SS` 时间显示、`-5s`/`+5s` 快进退与倍速切换；
 * - 未合成成片时展示浅灰虚线细边框占位审片台。
 */
@Composable
fun InlineCinemaPreviewPlayer(
    videoPath: String,
    aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    title: String = "",
    currentShotId: String = "",
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    seekRequest: Pair<Long, Long>? = null,
    onPositionChanged: (Long) -> Unit = {},
    onAddQuickReviewNoteWithTimestamp: ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = null,
    reviewNotes: List<ShotReviewNote> = emptyList(),
    film: FilmPlayback? = null,
    onCaptureFilmFrame: ((shotId: String, filmMs: Long) -> Unit)? = null,
    subtitleText: String = "",
    clips: List<PreviewClip> = emptyList(),
    activeShotStartOffsetMs: Long = 0L,
    activeShotTrimStartMs: Long = 0L,
    modifier: Modifier = Modifier
) {
    val resolvedRatio = remember(aspectRatio) { VideoAspectRatio.fromRatio(aspectRatio) }
    val previewAspectRatio = remember(resolvedRatio) {
        resolvedRatio.width.toFloat() / resolvedRatio.height.toFloat().coerceAtLeast(1f)
    }
    val trimmedPath = videoPath.trim()
    val videoFile = remember(trimmedPath) {
        trimmedPath.takeIf { it.isNotEmpty() }?.let { File(it) }
    }
    var videoFileState by remember(trimmedPath) {
        mutableStateOf(CachedPreviewFileState(exists = false, sizeBytes = 0L))
    }
    LaunchedEffect(trimmedPath) {
        videoFileState = if (videoFile == null) {
            CachedPreviewFileState(exists = false, sizeBytes = 0L)
        } else {
            withContext(Dispatchers.IO) {
                val valid = videoFile.exists() && videoFile.isFile
                val sizeBytes = if (valid) videoFile.length() else 0L
                CachedPreviewFileState(exists = valid && sizeBytes > 0L, sizeBytes = sizeBytes)
            }
        }
    }
    val hasValidVideo = videoFileState.exists

    val viewportModifier = if (resolvedRatio.isLandscape) {
        Modifier
            .fillMaxWidth()
            .aspectRatio(previewAspectRatio)
    } else {
        Modifier
            .heightIn(max = PORTRAIT_PREVIEW_MAX_HEIGHT)
            .aspectRatio(previewAspectRatio)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        // 顶栏：片名 + 画幅比例标签
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = HuangguoIcons.MovieCreation,
                    contentDescription = null,
                    tint = HuangguoColors.MangoGold,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = title.ifBlank { "成片审片台" },
                    color = HuangguoColors.TextPrimary,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(HuangguoColors.AccentSoftBg)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = resolvedRatio.displayName,
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (!hasValidVideo || videoFile == null) {
            PlaceholderPreviewStage(
                resolvedRatio = resolvedRatio,
                viewportModifier = viewportModifier
            )
        } else {
            ActiveCinemaPreviewStage(
                videoPath = trimmedPath,
                videoFile = videoFile,
                videoFileSizeBytes = videoFileState.sizeBytes,
                resolvedRatio = resolvedRatio,
                viewportModifier = viewportModifier,
                currentShotId = currentShotId,
                onAddQuickReviewNote = onAddQuickReviewNote,
                seekRequest = seekRequest,
                onPositionChanged = onPositionChanged,
                onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                reviewNotes = reviewNotes,
                film = film,
                onCaptureFilmFrame = onCaptureFilmFrame,
                subtitleText = subtitleText,
                clips = clips,
                activeShotStartOffsetMs = activeShotStartOffsetMs,
                activeShotTrimStartMs = activeShotTrimStartMs
            )
        }
    }
}

@Composable
private fun PlaceholderPreviewStage(
    resolvedRatio: VideoAspectRatio,
    viewportModifier: Modifier
) {
    val dashStrokeColor = HuangguoColors.BorderSubtle
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = viewportModifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.InsetSurface)
                .drawBehind {
                    val strokeWidthPx = 1.25.dp.toPx()
                    val cornerRadiusPx = 10.dp.toPx()
                    drawRoundRect(
                        color = dashStrokeColor,
                        cornerRadius = CornerRadius(cornerRadiusPx, cornerRadiusPx),
                        style = Stroke(
                            width = strokeWidthPx,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                        )
                    )
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(HuangguoColors.AccentSoftBg),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HuangguoIcons.VideoLibrary,
                        contentDescription = null,
                        tint = HuangguoColors.MangoGold,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "${resolvedRatio.ratio} 电影成片审片台 · 合成导出后可在此直接预览画质与字幕",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

private data class CachedPreviewFileState(
    val exists: Boolean,
    val sizeBytes: Long
)
