package com.huangguo.drama.ui.workbench

import android.net.Uri
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private val PORTRAIT_PREVIEW_MAX_HEIGHT = 260.dp
private const val SEEK_STEP_MS = 5_000L
private val PLAYBACK_SPEED_OPTIONS = listOf(
    0.75f to "0.75x",
    1.0f to "1.0x",
    1.5f to "1.5x",
    2.0f to "2.0x"
)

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
    val hasValidVideo = videoFile != null && videoFile.exists() && videoFile.isFile && videoFile.length() > 0L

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
                resolvedRatio = resolvedRatio,
                viewportModifier = viewportModifier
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveCinemaPreviewStage(
    videoPath: String,
    videoFile: File,
    resolvedRatio: VideoAspectRatio,
    viewportModifier: Modifier
) {
    val context = LocalContext.current
    var isPlaying by remember(videoPath) { mutableStateOf(false) }
    var isMuted by remember(videoPath) { mutableStateOf(false) }
    var playerFallback by remember(videoPath) { mutableStateOf(false) }
    var currentPositionMs by remember(videoPath) { mutableLongStateOf(0L) }
    var durationMs by remember(videoPath) { mutableLongStateOf(0L) }
    var isSeeking by remember(videoPath) { mutableStateOf(false) }
    var seekDraftPositionMs by remember(videoPath) { mutableLongStateOf(0L) }
    var playbackSpeed by remember(videoPath) { mutableFloatStateOf(1.0f) }

    val exoPlayer = remember(videoPath) {
        runCatching {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                repeatMode = Player.REPEAT_MODE_ONE
                prepare()
                playWhenReady = false
            }
        }.getOrNull()
    }

    DisposableEffect(videoPath) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                if (!playerFallback && exoPlayer?.playbackState == Player.STATE_READY) {
                    isPlaying = playing
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (!playerFallback && playbackState == Player.STATE_READY) {
                    val dur = runCatching { exoPlayer?.duration ?: 0L }.getOrDefault(0L)
                    if (dur > 0L) {
                        durationMs = dur
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playerFallback = true
            }
        }
        runCatching { exoPlayer?.addListener(listener) }
        onDispose {
            runCatching {
                exoPlayer?.removeListener(listener)
                exoPlayer?.stop()
                exoPlayer?.clearMediaItems()
                exoPlayer?.release()
            }
        }
    }

    val useStaticFallback = exoPlayer == null || playerFallback

    LaunchedEffect(videoPath, exoPlayer, useStaticFallback) {
        if (useStaticFallback || exoPlayer == null) return@LaunchedEffect
        while (true) {
            runCatching {
                val dur = exoPlayer.duration.takeIf { it > 0L } ?: 0L
                if (dur != durationMs) {
                    durationMs = dur
                }
                if (!isSeeking) {
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    if (pos != currentPositionMs) {
                        currentPositionMs = pos
                    }
                }
            }
            delay(250L)
        }
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = viewportModifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (useStaticFallback) HuangguoColors.InsetSurface else Color(0xFF0F172A))
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            if (useStaticFallback) {
                StaticReadyPreviewFallback(
                    fileName = videoFile.name,
                    fileSizeLabel = formatCompactFileSize(videoFile.length()),
                    aspectRatioLabel = resolvedRatio.ratio,
                    isPlaying = isPlaying
                )
            } else {
                AndroidView(
                    factory = { ctx ->
                        runCatching {
                            PlayerView(ctx).apply {
                                this.player = exoPlayer
                                useController = false
                            }
                        }.getOrElse {
                            playerFallback = true
                            View(ctx)
                        }
                    },
                    update = { view ->
                        if (view is PlayerView && view.player !== exoPlayer) {
                            view.player = exoPlayer
                        }
                    },
                    onRelease = { view ->
                        if (view is PlayerView) {
                            view.player = null
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))

    val displayPositionMs = if (isSeeking) seekDraftPositionMs else currentPositionMs
    val sliderMaxMs = durationMs.coerceAtLeast(1L)
    val sliderFraction = (displayPositionMs.toFloat() / sliderMaxMs.toFloat()).coerceIn(0f, 1f)

    val seekByDelta: (Long) -> Unit = { deltaMs ->
        val basePos = if (!useStaticFallback && exoPlayer != null) {
            runCatching { exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(currentPositionMs)
        } else {
            currentPositionMs
        }
        val maxTarget = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val targetMs = (basePos + deltaMs).coerceIn(0L, maxTarget)
        currentPositionMs = targetMs
        seekDraftPositionMs = targetMs
        runCatching { exoPlayer?.seekTo(targetMs) }
    }

    // 底部审片控制区：进度条 + 时间显示 + 播放/快进退/静音 + 倍速切换
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 进度拖动条 + MM:SS / MM:SS
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Slider(
                value = sliderFraction,
                onValueChange = { fraction ->
                    isSeeking = true
                    seekDraftPositionMs = (fraction * durationMs.coerceAtLeast(0L)).roundToLong()
                },
                onValueChangeFinished = {
                    val targetMs = seekDraftPositionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
                    currentPositionMs = targetMs
                    isSeeking = false
                    runCatching { exoPlayer?.seekTo(targetMs) }
                },
                valueRange = 0f..1f,
                colors = SliderDefaults.colors(
                    thumbColor = HuangguoColors.MangoGold,
                    activeTrackColor = HuangguoColors.MangoGold,
                    inactiveTrackColor = HuangguoColors.BorderSubtle
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(26.dp)
            )
            Text(
                text = "${formatPlayerTimeMmSs(displayPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }

        // 主播放控制行：播放/暂停 + -5s / +5s + 静音 + 体积
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f)
            ) {
                MinimalControlChip(
                    label = if (isPlaying) "暂停" else "播放",
                    icon = if (isPlaying) HuangguoIcons.Pause else HuangguoIcons.PlayCircle,
                    isActive = isPlaying,
                    onClick = {
                        val nextPlaying = !isPlaying
                        isPlaying = nextPlaying
                        runCatching {
                            if (nextPlaying) {
                                exoPlayer?.play()
                            } else {
                                exoPlayer?.pause()
                            }
                        }
                    }
                )
                MinimalControlChip(
                    label = "-5s",
                    icon = null,
                    isActive = false,
                    onClick = { seekByDelta(-SEEK_STEP_MS) }
                )
                MinimalControlChip(
                    label = "+5s",
                    icon = null,
                    isActive = false,
                    onClick = { seekByDelta(SEEK_STEP_MS) }
                )
                MinimalControlChip(
                    label = if (isMuted) "取消静音" else "静音",
                    icon = null,
                    isActive = isMuted,
                    onClick = {
                        val nextMuted = !isMuted
                        isMuted = nextMuted
                        runCatching {
                            exoPlayer?.volume = if (nextMuted) 0f else 1f
                        }
                    }
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Text(
                text = formatCompactFileSize(videoFile.length()),
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }

        // 倍速切换行：0.75x / 1.0x / 1.5x / 2.0x
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "倍速",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
            PLAYBACK_SPEED_OPTIONS.forEach { (speed, label) ->
                val selected = abs(playbackSpeed - speed) < 0.01f
                MinimalControlChip(
                    label = label,
                    icon = null,
                    isActive = selected,
                    onClick = {
                        playbackSpeed = speed
                        runCatching {
                            exoPlayer?.setPlaybackParameters(PlaybackParameters(speed))
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun StaticReadyPreviewFallback(
    fileName: String,
    fileSizeLabel: String,
    aspectRatioLabel: String,
    isPlaying: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(HuangguoColors.SuccessSoftBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (isPlaying) HuangguoIcons.Pause else HuangguoIcons.PlayCircle,
                contentDescription = null,
                tint = HuangguoColors.EmeraldDone,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "成片已就绪 · $aspectRatioLabel",
            color = HuangguoColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = "$fileName ($fileSizeLabel)",
            color = HuangguoColors.TextMuted,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun MinimalControlChip(
    label: String,
    icon: ImageVector?,
    isActive: Boolean,
    onClick: () -> Unit
) {
    val bgColor = if (isActive) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard
    val borderColor = if (isActive) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle
    val contentColor = if (isActive) HuangguoColors.MangoGold else HuangguoColors.TextPrimary

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(
            text = label,
            color = contentColor,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

internal fun formatPlayerTimeMmSs(timeMs: Long): String {
    val totalSeconds = timeMs.coerceAtLeast(0L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

private fun formatCompactFileSize(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safeBytes / (1024.0 * 1024.0))
        safeBytes >= 1024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1024.0)
        else -> "$safeBytes B"
    }
}
