@file:Suppress("UnsafeOptInUsageError")

package com.huangguo.drama.ui.workbench

import android.net.Uri
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private const val SEEK_STEP_MS = 5_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActiveCinemaPreviewStage(
    videoPath: String,
    videoFile: File,
    videoFileSizeBytes: Long = 0L,
    resolvedRatio: VideoAspectRatio,
    viewportModifier: Modifier,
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
    activeShotTrimStartMs: Long = 0L
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isPlaying by remember(videoPath) { mutableStateOf(false) }
    var isMuted by remember(videoPath) { mutableStateOf(false) }
    var playerFallback by remember(videoPath) { mutableStateOf(false) }
    var currentPositionMs by remember(videoPath) { mutableLongStateOf(0L) }
    var durationMs by remember(videoPath) { mutableLongStateOf(0L) }
    var isSeeking by remember(videoPath) { mutableStateOf(false) }
    var seekDraftPositionMs by remember(videoPath) { mutableLongStateOf(0L) }
    var playbackSpeed by remember(videoPath) { mutableFloatStateOf(1.0f) }
    var showQuickReviewBar by remember(videoPath) { mutableStateOf(false) }
    var subtitlesEnabled by remember(videoPath) { mutableStateOf(true) }
    var abLoopState by remember(videoPath) { mutableStateOf(AbLoopState()) }
    var isFullscreen by remember(videoPath) { mutableStateOf(false) }

    val exoPlayer = remember(videoPath) {
        var createdPlayer: ExoPlayer? = null
        try {
            ExoPlayer.Builder(context).build().also { createdPlayer = it }.apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                repeatMode = Player.REPEAT_MODE_ONE
                prepare()
                playWhenReady = false
            }
        } catch (_: Throwable) {
            runCatching { createdPlayer?.release() }
            null
        }
    }

    DisposableEffect(videoPath, exoPlayer) {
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
                isPlaying = false
                runCatching {
                    exoPlayer?.stop()
                    exoPlayer?.clearMediaItems()
                }
            }
        }
        runCatching { exoPlayer?.addListener(listener) }
        onDispose {
            runCatching { exoPlayer?.removeListener(listener) }
            runCatching { exoPlayer?.release() }
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                runCatching { exoPlayer?.pause() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val useStaticFallback = exoPlayer == null || playerFallback
    val reportPosition by rememberUpdatedState(onPositionChanged)

    LaunchedEffect(seekRequest, exoPlayer, playerFallback) {
        val request = seekRequest ?: return@LaunchedEffect
        val maxTarget = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val targetMs = request.first.coerceIn(0L, maxTarget)
        currentPositionMs = targetMs
        seekDraftPositionMs = targetMs
        isSeeking = false
        val activePlayer = exoPlayer
        if (!playerFallback && activePlayer != null) {
            runCatching { activePlayer.seekTo(targetMs) }
        }
        onPositionChanged(targetMs)
    }

    LaunchedEffect(videoPath, exoPlayer, playerFallback, abLoopState) {
        val activePlayer = exoPlayer
        if (playerFallback || activePlayer == null) return@LaunchedEffect
        while (true) {
            runCatching {
                val dur = activePlayer.duration.takeIf { it > 0L } ?: 0L
                if (dur != durationMs) {
                    durationMs = dur
                }
                if (!isSeeking) {
                    val pos = activePlayer.currentPosition.coerceAtLeast(0L)
                    val loopStart = abLoopState.loopStartMs
                    val loopEnd = abLoopState.loopEndMs
                    if (abLoopState.isActive && loopStart != null && loopEnd != null && pos >= loopEnd) {
                        activePlayer.seekTo(loopStart)
                        currentPositionMs = loopStart
                        reportPosition(loopStart)
                    } else if (pos != currentPositionMs) {
                        currentPositionMs = pos
                        reportPosition(pos)
                    }
                }
            }
            delay(if (abLoopState.isActive) 100L else 250L)
        }
    }

    val subtitles = remember(clips) { buildPreviewClipTimelineEntries(clips).associate { it.clip.shotId to it.subtitleText } }
    val displayPositionMs = if (isSeeking) seekDraftPositionMs else currentPositionMs
    val active = film?.locate(displayPositionMs)
    val activeSubtitle = active?.let { subtitles[it.shotId] }.orEmpty()
    val canAnnotate = active != null && !useStaticFallback && !isSeeking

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
                    fileSizeLabel = formatCompactFileSize(videoFileSizeBytes),
                    aspectRatioLabel = resolvedRatio.ratio,
                    isPlaying = isPlaying
                )
            } else if (isFullscreen) {
                Text(
                    text = "全屏审片中",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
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
            if (subtitlesEnabled && !isFullscreen && activeSubtitle.isNotBlank()) {
                PreviewSubtitleTextOverlay(subtitleText = activeSubtitle)
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    val sliderMaxMs = durationMs.coerceAtLeast(1L)
    val sliderFraction = (displayPositionMs.toFloat() / sliderMaxMs.toFloat()).coerceIn(0f, 1f)

    val seekByDelta: (Long) -> Unit = { deltaMs ->
        val activePlayer = exoPlayer
        val basePos = if (!playerFallback && activePlayer != null) {
            runCatching { activePlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(currentPositionMs)
        } else {
            currentPositionMs
        }
        val targetMs = computeFrameStepMs(basePos, deltaMs, durationMs)
        currentPositionMs = targetMs
        seekDraftPositionMs = targetMs
        runCatching { exoPlayer?.seekTo(targetMs) }
        onPositionChanged(targetMs)
    }

    val stepByFrame: (Long) -> Unit = { deltaMs ->
        runCatching { exoPlayer?.pause() }
        isPlaying = false
        seekByDelta(deltaMs)
    }

    val jumpToTimestamp: (Long) -> Unit = { targetMs ->
        val maxTarget = if (durationMs > 0L) durationMs else Long.MAX_VALUE
        val clamped = targetMs.coerceIn(0L, maxTarget)
        currentPositionMs = clamped
        seekDraftPositionMs = clamped
        isSeeking = false
        runCatching { exoPlayer?.seekTo(clamped) }
        onPositionChanged(clamped)
    }

    val timecodeText = if (!isPlaying) {
        "${formatPreciseTimecodeMs(displayPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
    } else {
        "${formatPlayerTimeMmSs(displayPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
    }

    // 底部审片控制区：进度条 + 时间显示 + 播放/快进退/逐帧/字幕/A-B/全屏 + 倍速切换
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // 进度拖动条 + MM:SS(.mmm 暂停时) / MM:SS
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
                    onPositionChanged(targetMs)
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
                text = timecodeText,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }

        // 主播放控制行：播放/暂停 + ±1帧 + -5s / +5s + 静音 + 字幕 + A-B + 全屏 + 体积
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
                        }.onFailure { isPlaying = false; playerFallback = true }
                    }
                )
                MinimalControlChip(
                    label = "-1帧",
                    icon = null,
                    isActive = false,
                    onClick = { stepByFrame(-FRAME_STEP_MS) }
                )
                MinimalControlChip(
                    label = "+1帧",
                    icon = null,
                    isActive = false,
                    onClick = { stepByFrame(FRAME_STEP_MS) }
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
                MinimalControlChip(
                    label = if (subtitlesEnabled) "字幕开" else "字幕关",
                    icon = null,
                    isActive = subtitlesEnabled,
                    onClick = { subtitlesEnabled = !subtitlesEnabled }
                )
                MinimalControlChip(
                    label = formatAbLoopLabel(abLoopState),
                    icon = null,
                    isActive = abLoopState.hasOnlyStart || abLoopState.isActive,
                    onClick = { abLoopState = nextAbLoopState(abLoopState, displayPositionMs) }
                )
                MinimalControlChip(
                    label = if (isFullscreen) "退出全屏" else "全屏",
                    icon = null,
                    isActive = isFullscreen,
                    onClick = { isFullscreen = !isFullscreen }
                )
                if (onCaptureFilmFrame != null && canAnnotate && active?.nextId != null) {
                    MinimalControlChip(
                        label = "抓当前帧→下镜首帧",
                        icon = null,
                        isActive = false,
                        onClick = {
                            val now = exoPlayer?.currentPosition ?: return@MinimalControlChip
                            val frame = film?.locate(now) ?: return@MinimalControlChip
                            if (frame.nextId != null) onCaptureFilmFrame(frame.shotId, now)
                        }
                    )
                }
                val hasQuickReviewHandler = onAddQuickReviewNote != null || onAddQuickReviewNoteWithTimestamp != null
                if (hasQuickReviewHandler && canAnnotate) {
                    MinimalControlChip(
                        label = if (showQuickReviewBar) "收起批注" else "记批注",
                        icon = null,
                        isActive = showQuickReviewBar,
                        onClick = { showQuickReviewBar = !showQuickReviewBar }
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Text(
                text = formatCompactFileSize(videoFileSizeBytes),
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
        ReviewNoteTimelineRow(
            reviewNotes = reviewNotes,
            onJumpToTimestamp = jumpToTimestamp
        )
        val hasQuickReviewHandler = onAddQuickReviewNote != null || onAddQuickReviewNoteWithTimestamp != null
        if (showQuickReviewBar && hasQuickReviewHandler && canAnnotate && active != null) {
            val baseLabel = "当前镜头"
            InlineQuickReviewNoteBar(
                shotLabel = "$baseLabel · ${formatPlayerTimeMmSs(displayPositionMs)}",
                onSave = { tag, comment ->
                    val capturedMs = displayPositionMs.coerceAtLeast(0L)
                    if (onAddQuickReviewNoteWithTimestamp != null) {
                        onAddQuickReviewNoteWithTimestamp(active.shotId, tag, comment, capturedMs)
                    } else {
                        onAddQuickReviewNote?.invoke(active.shotId, tag, comment)
                    }
                    showQuickReviewBar = false
                },
                onCancel = { showQuickReviewBar = false }
            )
        }
    }

    if (isFullscreen && !playerFallback && exoPlayer != null) {
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .padding(12.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = videoFile.name,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    MinimalControlChip(
                        label = "退出全屏",
                        icon = null,
                        isActive = true,
                        onClick = { isFullscreen = false }
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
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
                    if (subtitlesEnabled && activeSubtitle.isNotBlank()) {
                        PreviewSubtitleTextOverlay(subtitleText = activeSubtitle)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                runCatching { exoPlayer.seekTo(targetMs) }
                                onPositionChanged(targetMs)
                            },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = HuangguoColors.MangoGold,
                                activeTrackColor = HuangguoColors.MangoGold,
                                inactiveTrackColor = HuangguoColors.BorderSubtle
                            ),
                            modifier = Modifier.weight(1f).height(26.dp)
                        )
                        Text(
                            text = timecodeText,
                            color = Color.White,
                            fontSize = 11.sp
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MinimalControlChip(
                            label = if (isPlaying) "暂停" else "播放",
                            icon = if (isPlaying) HuangguoIcons.Pause else HuangguoIcons.PlayCircle,
                            isActive = isPlaying,
                            onClick = {
                                val nextPlaying = !isPlaying
                                isPlaying = nextPlaying
                                runCatching {
                                    if (nextPlaying) exoPlayer.play() else exoPlayer.pause()
                                }.onFailure { isPlaying = false; playerFallback = true }
                            }
                        )
                        MinimalControlChip(
                            label = "-1帧",
                            icon = null,
                            isActive = false,
                            onClick = { stepByFrame(-FRAME_STEP_MS) }
                        )
                        MinimalControlChip(
                            label = "+1帧",
                            icon = null,
                            isActive = false,
                            onClick = { stepByFrame(FRAME_STEP_MS) }
                        )
                        MinimalControlChip(
                            label = if (subtitlesEnabled) "字幕开" else "字幕关",
                            icon = null,
                            isActive = subtitlesEnabled,
                            onClick = { subtitlesEnabled = !subtitlesEnabled }
                        )
                        MinimalControlChip(
                            label = formatAbLoopLabel(abLoopState),
                            icon = null,
                            isActive = abLoopState.hasOnlyStart || abLoopState.isActive,
                            onClick = { abLoopState = nextAbLoopState(abLoopState, displayPositionMs) }
                        )
                    }
                }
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

private fun formatCompactFileSize(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safeBytes / (1024.0 * 1024.0))
        safeBytes >= 1024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1024.0)
        else -> "$safeBytes B"
    }
}
