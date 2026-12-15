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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.ui.PlayerView
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.EpisodeAudioMixPipeline
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * 直接串联已出片分镜的无渲染整集预演。
 * 每段视频按时间轴裁剪，并在存在配音时合并对应 WAV/MP4 音频源。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InlineCinemaPreviewPlaylist(
    clips: List<PreviewClip>,
    aspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    title: String = "未渲染整集预演",
    bgmPath: String = "",
    bgmVolume: Float = 0f,
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    seekRequest: Pair<Long, Long>? = null,
    onPositionChanged: (Long) -> Unit = {},
    onAddQuickReviewNoteWithTimestamp: ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = null,
    reviewNotes: List<ShotReviewNote> = emptyList(),
    onCaptureCurrentFrameAsNextFirstFrame: ((shotId: String, sourceTimestampMs: Long) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    // Drop the old player immediately on source changes, before file checks finish.
    // Timing-only edits can keep the current position in the same playlist.
    val sourcesKey = remember(clips) { clips.map { it.shotId to it.videoPath } }
    var playableClips by remember(sourcesKey) { mutableStateOf<List<PreviewClip>?>(null) }
    LaunchedEffect(clips) {
        playableClips = withContext(Dispatchers.IO) {
            clips.filter { it.hasPlayableVideo() }
        }
    }
    val validClips = playableClips.orEmpty()
    if (validClips.isEmpty()) {
        Text(
            text = if (playableClips == null) "正在检查分镜视频…" else "没有可播放的本地分镜视频文件",
            color = HuangguoColors.TextSecondary,
            fontSize = 13.sp,
            modifier = modifier.padding(vertical = 32.dp)
        )
        return
    }

    val resolvedRatio = remember(aspectRatio) { VideoAspectRatio.fromRatio(aspectRatio) }
    val previewAspectRatio = remember(resolvedRatio) {
        resolvedRatio.width.toFloat() / resolvedRatio.height.toFloat().coerceAtLeast(1f)
    }
    val viewportModifier = if (resolvedRatio.isLandscape) {
        Modifier.fillMaxWidth().aspectRatio(previewAspectRatio)
    } else {
        Modifier.heightIn(max = PORTRAIT_PREVIEW_MAX_HEIGHT).aspectRatio(previewAspectRatio)
    }
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isPlaying by remember { mutableStateOf(false) }
    var playerFallback by remember { mutableStateOf(false) }
    var currentPositionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var currentClipIndex by remember { mutableIntStateOf(0) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showQuickReviewBar by remember { mutableStateOf(false) }
    var subtitlesEnabled by remember { mutableStateOf(true) }
    var abLoopState by remember(validClips) { mutableStateOf(AbLoopState()) }
    var isFullscreen by remember { mutableStateOf(false) }
    val clipDurationsMs = remember(validClips) { validClips.map { resolvePreviewClipDurationMs(it) } }
    val clipOffsetsMs = remember(clipDurationsMs) {
        var acc = 0L
        clipDurationsMs.map { dur ->
            val start = acc
            acc += dur
            start
        }
    }
    var lastReportedGlobalPosMs by remember { mutableLongStateOf(-1L) }
    val latestValidClips by rememberUpdatedState(validClips)
    val reportPosition by rememberUpdatedState(onPositionChanged)

    val player = remember {
        var createdPlayer: ExoPlayer? = null
        try {
            ExoPlayer.Builder(context).build().also { createdPlayer = it }.apply {
                repeatMode = Player.REPEAT_MODE_ALL
                playWhenReady = false
            }
        } catch (_: Throwable) {
            runCatching { createdPlayer?.release() }
            null
        }
    }

    val delayedVoiceDir = remember { File(context.cacheDir, "preview_voice_${java.util.UUID.randomUUID()}") }
    LaunchedEffect(validClips) {
        val activePlayer = player ?: return@LaunchedEffect
        runCatching {
            val audioPlans = withContext(Dispatchers.IO) {
                validClips.map { clip ->
                    val plan = resolveSinglePeriodPreviewAudioPlan(clip)
                    if (plan.leadingSilenceMs <= 0L) clip to plan else {
                        val voice = requireNotNull(clip.audioFile)
                        val hash = java.util.UUID.nameUUIDFromBytes("${voice.absolutePath}:${voice.lastModified()}:${voice.length()}:${plan.leadingSilenceMs}".toByteArray())
                        delayedVoiceDir.mkdirs()
                        val output = File(delayedVoiceDir, "$hash.wav")
                        if (!output.isFile) {
                            val decoded = File(delayedVoiceDir, "${hash}_decoded.wav")
                            val owner = coroutineContext
                            try {
                                val pcm = EpisodeAudioMixPipeline.ensurePcm16MonoWav(voice, decoded) { owner.ensureActive() }
                                check(EpisodeAudioMixPipeline.applyAudioOffsetToWav(pcm, output, plan.leadingSilenceMs) { owner.ensureActive() } == output)
                            } finally { decoded.delete() }
                        }
                        clip.copy(audioPath = output.absolutePath) to plan
                    }
                }
            }
            val hadExistingItems = activePlayer.mediaItemCount > 0
            val savedIndex = if (hadExistingItems) {
                activePlayer.currentMediaItemIndex.coerceAtLeast(0)
            } else {
                currentClipIndex.coerceAtLeast(0)
            }
            val savedPositionMs = if (hadExistingItems) {
                activePlayer.currentPosition.coerceAtLeast(0L)
            } else {
                currentPositionMs.coerceAtLeast(0L)
            }
            val wasPlaying = if (hadExistingItems) activePlayer.playWhenReady else isPlaying

            val factory: MediaSource.Factory = DefaultMediaSourceFactory(context)
            val sources = validClips.mapIndexedNotNull { index, clip ->
                val videoItem = buildPreviewVideoItem(clip) ?: return@mapIndexedNotNull null
                val videoSource = factory.createMediaSource(videoItem)
                val (audioClip, plan) = audioPlans[index]
                val audioSource = buildPreviewAudioSource(factory, audioClip, plan)
                if (audioSource != null) {
                    MergingMediaSource(true, videoSource, audioSource)
                } else {
                    videoSource
                }
            }
            if (sources.isEmpty()) {
                activePlayer.clearMediaItems()
                playerFallback = true
                return@LaunchedEffect
            }
            val targetIndex = savedIndex.coerceIn(0, sources.lastIndex)
            val targetClipDurationMs = clipDurationsMs.getOrNull(targetIndex)?.coerceAtLeast(0L) ?: 0L
            val targetPositionMs = if (targetClipDurationMs > 0L) {
                savedPositionMs.coerceIn(0L, targetClipDurationMs)
            } else {
                savedPositionMs
            }
            playerFallback = false
            activePlayer.setMediaSources(sources, targetIndex, targetPositionMs)
            activePlayer.setPlaybackParameters(PlaybackParameters(playbackSpeed))
            activePlayer.prepare()
            activePlayer.playWhenReady = wasPlaying
            currentClipIndex = targetIndex
            currentPositionMs = targetPositionMs
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            playerFallback = true
            isPlaying = false
        }
    }

    val trimmedBgmPath = bgmPath.trim()
    var bgmFile by remember(trimmedBgmPath) { mutableStateOf<File?>(null) }
    LaunchedEffect(trimmedBgmPath) {
        bgmFile = if (trimmedBgmPath.isBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                File(trimmedBgmPath).takeIf { it.exists() && it.isFile && it.length() > 0L }
            }
        }
    }
    val bgmPlayer = remember(bgmFile) {
        val file = bgmFile ?: return@remember null
        var createdPlayer: ExoPlayer? = null
        try {
            ExoPlayer.Builder(context).build().also { createdPlayer = it }.apply {
                setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                repeatMode = Player.REPEAT_MODE_ONE
                volume = resolvePreviewBgmGain(bgmVolume, hasVoice = false)
                prepare()
                playWhenReady = false
            }
        } catch (_: Throwable) {
            runCatching { createdPlayer?.release() }
            null
        }
    }

    DisposableEffect(Unit) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val lastIdx = latestValidClips.lastIndex
                currentClipIndex = if (lastIdx >= 0) {
                    runCatching {
                        player?.currentMediaItemIndex?.coerceIn(0, lastIdx) ?: 0
                    }.getOrDefault(0)
                } else {
                    0
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    durationMs = runCatching {
                        player?.duration?.coerceAtLeast(0L) ?: 0L
                    }.getOrDefault(0L)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                playerFallback = true
                isPlaying = false
                runCatching {
                    player?.stop()
                    player?.clearMediaItems()
                }
            }
        }
        runCatching { player?.addListener(listener) }
        onDispose {
            runCatching { player?.removeListener(listener) }
            runCatching { player?.release() }
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                runCatching { delayedVoiceDir.deleteRecursively() }
            })
        }
    }

    DisposableEffect(bgmPlayer) {
        onDispose {
            runCatching { bgmPlayer?.release() }
        }
    }

    DisposableEffect(lifecycleOwner, player, bgmPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                runCatching {
                    player?.pause()
                    bgmPlayer?.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(player, bgmPlayer, isPlaying, playerFallback) {
        if (isPlaying && player != null && !playerFallback) {
            runCatching { bgmPlayer?.play() }
        } else {
            runCatching { bgmPlayer?.pause() }
        }
    }

    LaunchedEffect(seekRequest, player, bgmPlayer, playerFallback, validClips) {
        val request = seekRequest ?: return@LaunchedEffect
        val targetGlobalMs = request.first.coerceAtLeast(0L)
        val (targetClipIdx, localPosMs) = resolvePlaylistSeekTarget(clipDurationsMs, targetGlobalMs)
        currentClipIndex = targetClipIdx.coerceIn(0, validClips.lastIndex)
        currentPositionMs = localPosMs
        if (player != null && !playerFallback) {
            runCatching { player.seekTo(currentClipIndex, localPosMs) }
        }
        seekLoopingPlayer(bgmPlayer, targetGlobalMs)
        if (targetGlobalMs != lastReportedGlobalPosMs) {
            lastReportedGlobalPosMs = targetGlobalMs
            onPositionChanged(targetGlobalMs)
        }
    }

    LaunchedEffect(validClips, player, bgmPlayer, playerFallback, abLoopState) {
        if (player == null || playerFallback) return@LaunchedEffect
        while (true) {
            runCatching {
                val pos = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration.coerceAtLeast(0L)
                val idx = player.currentMediaItemIndex.coerceIn(0, validClips.lastIndex)
                currentPositionMs = pos
                durationMs = dur
                currentClipIndex = idx
                val globalPos = clipOffsetsMs.getOrElse(idx) { 0L } + pos
                val loopStart = abLoopState.loopStartMs
                val loopEnd = abLoopState.loopEndMs
                if (abLoopState.isActive && loopStart != null && loopEnd != null && globalPos >= loopEnd) {
                    val (targetClipIdx, localPosMs) = resolvePlaylistSeekTarget(clipDurationsMs, loopStart)
                    currentClipIndex = targetClipIdx.coerceIn(0, validClips.lastIndex)
                    currentPositionMs = localPosMs
                    player.seekTo(currentClipIndex, localPosMs)
                    seekLoopingPlayer(bgmPlayer, loopStart)
                    lastReportedGlobalPosMs = loopStart
                    reportPosition(loopStart)
                } else if (globalPos != lastReportedGlobalPosMs) {
                    lastReportedGlobalPosMs = globalPos
                    reportPosition(globalPos)
                }
            }
            delay(if (abLoopState.isActive) 100L else 250L)
        }
    }

    val safeClipIndex = currentClipIndex.coerceIn(0, validClips.lastIndex)
    val currentClip = validClips[safeClipIndex]
    var currentVoiceTiming by remember(validClips, safeClipIndex) {
        mutableStateOf(
            PreviewAudioTiming(
                hasVoiceAudio = false,
                leadingSilenceMs = 0L,
                trailingSilenceMs = 0L,
                audioStartMs = 0L,
                audioEndMs = 0L
            )
        )
    }
    LaunchedEffect(currentClip) {
        currentVoiceTiming = withContext(Dispatchers.IO) {
            resolvePreviewAudioTiming(currentClip)
        }
    }
    LaunchedEffect(bgmPlayer, bgmVolume, currentVoiceTiming, playerFallback) {
        val targetGain = resolvePreviewBgmGain(bgmVolume, currentVoiceTiming.hasVoiceAudio)
        runCatching {
            if (bgmPlayer != null && abs(bgmPlayer.volume - targetGain) > 0.001f) {
                bgmPlayer.volume = targetGain
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                color = HuangguoColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "镜头 ${safeClipIndex + 1}/${validClips.size}",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = viewportModifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (playerFallback) HuangguoColors.InsetSurface else Color(0xFF0F172A)),
                contentAlignment = Alignment.Center
            ) {
                if (player == null || playerFallback) {
                    Text(
                        text = "播放器暂不可用，仍可继续合成导出",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 12.sp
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
                                    this.player = player
                                    useController = false
                                }
                            }.getOrElse {
                                playerFallback = true
                                View(ctx)
                            }
                        },
                        update = { view ->
                            if (view is PlayerView && view.player !== player) view.player = player
                        },
                        onRelease = { view ->
                            if (view is PlayerView) view.player = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (subtitlesEnabled) {
                        PreviewSubtitleOverlay(currentClip, currentPositionMs)
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = buildPreviewMetaLabel(currentClip),
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (bgmFile != null && bgmPlayer != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "BGM ${formatPreviewBgmPercent(bgmVolume)} · ${if (currentVoiceTiming.hasVoiceAudio) "人声闪避中" else "常规循环"}",
                color = HuangguoColors.TextMuted,
                fontSize = 10.5.sp,
                maxLines = 1
            )
        }
        val stepFrame: (Long) -> Unit = { deltaMs ->
            runCatching {
                player?.pause()
                bgmPlayer?.pause()
            }
            isPlaying = false
            val basePos = if (player != null && !playerFallback) {
                runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(currentPositionMs)
            } else {
                currentPositionMs
            }
            val clipDur = durationMs.takeIf { it > 0L } ?: clipDurationsMs.getOrElse(currentClipIndex) { 0L }
            val targetLocalMs = computeFrameStepMs(basePos, deltaMs, clipDur)
            currentPositionMs = targetLocalMs
            runCatching { player?.seekTo(targetLocalMs) }
            val globalTarget = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + targetLocalMs
            seekLoopingPlayer(bgmPlayer, globalTarget)
            lastReportedGlobalPosMs = globalTarget
            onPositionChanged(globalTarget)
        }
        val jumpToGlobalMs: (Long) -> Unit = { targetGlobalMs ->
            val safeGlobalMs = targetGlobalMs.coerceAtLeast(0L)
            val (targetClipIdx, localPosMs) = resolvePlaylistSeekTarget(clipDurationsMs, safeGlobalMs)
            currentClipIndex = targetClipIdx.coerceIn(0, validClips.lastIndex)
            currentPositionMs = localPosMs
            if (player != null && !playerFallback) {
                runCatching { player.seekTo(currentClipIndex, localPosMs) }
            }
            seekLoopingPlayer(bgmPlayer, safeGlobalMs)
            lastReportedGlobalPosMs = safeGlobalMs
            onPositionChanged(safeGlobalMs)
        }
        val playlistTimeLabel = if (!isPlaying) {
            "${formatPreciseTimecodeMs(currentPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
        } else {
            "${formatPlayerTimeMmSs(currentPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Slider(
                value = if (durationMs > 0L) (currentPositionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                onValueChange = { fraction ->
                    val target = (durationMs * fraction).roundToLong()
                    currentPositionMs = target
                    runCatching { player?.seekTo(target) }
                    val globalTarget = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + target
                    seekLoopingPlayer(bgmPlayer, globalTarget)
                    lastReportedGlobalPosMs = globalTarget
                    onPositionChanged(globalTarget)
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
                text = playlistTimeLabel,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1
            )
        }
        val globalPositionMs = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + currentPositionMs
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
                    runCatching { if (isPlaying) player?.pause() else player?.play() }.onFailure { playerFallback = true }
                }
            )
            MinimalControlChip(
                label = "-1帧",
                icon = null,
                isActive = false,
                onClick = { stepFrame(-FRAME_STEP_MS) }
            )
            MinimalControlChip(
                label = "+1帧",
                icon = null,
                isActive = false,
                onClick = { stepFrame(FRAME_STEP_MS) }
            )
            MinimalControlChip(
                label = "重播",
                icon = null,
                isActive = false,
                onClick = {
                    currentClipIndex = 0
                    currentPositionMs = 0L
                    runCatching { player?.seekTo(0, 0L) }
                    seekLoopingPlayer(bgmPlayer, 0L)
                    lastReportedGlobalPosMs = 0L
                    onPositionChanged(0L)
                    runCatching { player?.play() }.onFailure { playerFallback = true }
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
                onClick = { abLoopState = nextAbLoopState(abLoopState, globalPositionMs) }
            )
            MinimalControlChip(
                label = if (isFullscreen) "退出全屏" else "全屏",
                icon = null,
                isActive = isFullscreen,
                onClick = { isFullscreen = !isFullscreen }
            )
            if (onCaptureCurrentFrameAsNextFirstFrame != null) {
                MinimalControlChip(
                    label = "抓当前帧→下镜首帧",
                    icon = null,
                    isActive = false,
                    onClick = {
                        val sourceMs = resolveSourceFrameTimestampMs(currentClip.trimStartMs, currentPositionMs)
                        onCaptureCurrentFrameAsNextFirstFrame(currentClip.shotId, sourceMs)
                    }
                )
            }
            val hasQuickReviewCallback = onAddQuickReviewNote != null || onAddQuickReviewNoteWithTimestamp != null
            if (hasQuickReviewCallback) {
                MinimalControlChip(
                    label = if (showQuickReviewBar) "收起批注" else "记批注",
                    icon = null,
                    isActive = showQuickReviewBar,
                    onClick = { showQuickReviewBar = !showQuickReviewBar }
                )
            }
            PLAYBACK_SPEED_OPTIONS.forEach { (speed, label) ->
                MinimalControlChip(
                    label = label,
                    icon = null,
                    isActive = abs(playbackSpeed - speed) < 0.01f,
                    onClick = {
                        playbackSpeed = speed
                        runCatching {
                            player?.setPlaybackParameters(PlaybackParameters(speed))
                            bgmPlayer?.setPlaybackParameters(PlaybackParameters(speed))
                        }
                    }
                )
            }
        }
        ReviewNoteTimelineRow(
            reviewNotes = reviewNotes,
            onJumpToTimestamp = jumpToGlobalMs
        )
        val hasQuickReviewHandler = onAddQuickReviewNote != null || onAddQuickReviewNoteWithTimestamp != null
        if (showQuickReviewBar && hasQuickReviewHandler) {
            Spacer(modifier = Modifier.height(8.dp))
            InlineQuickReviewNoteBar(
                shotLabel = "镜 #${currentClip.shotNumber} · ${formatPlayerTimeMmSs(globalPositionMs)}",
                onSave = { tag, comment ->
                    val capturedMs = globalPositionMs.coerceAtLeast(0L)
                    if (onAddQuickReviewNoteWithTimestamp != null) {
                        onAddQuickReviewNoteWithTimestamp(currentClip.shotId, tag, comment, capturedMs)
                    } else {
                        onAddQuickReviewNote?.invoke(currentClip.shotId, tag, comment)
                    }
                    showQuickReviewBar = false
                },
                onCancel = { showQuickReviewBar = false }
            )
        }
    }

    if (isFullscreen && player != null && !playerFallback) {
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
                        text = "$title · 镜头 ${safeClipIndex + 1}/${validClips.size}",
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
                                    this.player = player
                                    useController = false
                                }
                            }.getOrElse {
                                playerFallback = true
                                View(ctx)
                            }
                        },
                        update = { view ->
                            if (view is PlayerView && view.player !== player) view.player = player
                        },
                        onRelease = { view ->
                            if (view is PlayerView) view.player = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    if (subtitlesEnabled) {
                        PreviewSubtitleOverlay(currentClip, currentPositionMs)
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Slider(
                            value = if (durationMs > 0L) (currentPositionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f,
                            onValueChange = { fraction ->
                                val target = (durationMs * fraction).roundToLong()
                                currentPositionMs = target
                                runCatching { player.seekTo(target) }
                                val globalTarget = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + target
                                seekLoopingPlayer(bgmPlayer, globalTarget)
                                lastReportedGlobalPosMs = globalTarget
                                onPositionChanged(globalTarget)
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
                            text = if (!isPlaying) {
                                "${formatPreciseTimecodeMs(currentPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
                            } else {
                                "${formatPlayerTimeMmSs(currentPositionMs)} / ${formatPlayerTimeMmSs(durationMs)}"
                            },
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
                            onClick = { runCatching { if (isPlaying) player.pause() else player.play() }.onFailure { playerFallback = true } }
                        )
                        MinimalControlChip(
                            label = "-1帧",
                            icon = null,
                            isActive = false,
                            onClick = {
                                runCatching {
                                    player.pause()
                                    bgmPlayer?.pause()
                                }
                                isPlaying = false
                                val clipDur = durationMs.takeIf { it > 0L } ?: clipDurationsMs.getOrElse(currentClipIndex) { 0L }
                                val target = computeFrameStepMs(currentPositionMs, -FRAME_STEP_MS, clipDur)
                                currentPositionMs = target
                                runCatching { player.seekTo(target) }
                                val globalTarget = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + target
                                seekLoopingPlayer(bgmPlayer, globalTarget)
                                lastReportedGlobalPosMs = globalTarget
                                onPositionChanged(globalTarget)
                            }
                        )
                        MinimalControlChip(
                            label = "+1帧",
                            icon = null,
                            isActive = false,
                            onClick = {
                                runCatching {
                                    player.pause()
                                    bgmPlayer?.pause()
                                }
                                isPlaying = false
                                val clipDur = durationMs.takeIf { it > 0L } ?: clipDurationsMs.getOrElse(currentClipIndex) { 0L }
                                val target = computeFrameStepMs(currentPositionMs, FRAME_STEP_MS, clipDur)
                                currentPositionMs = target
                                runCatching { player.seekTo(target) }
                                val globalTarget = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + target
                                seekLoopingPlayer(bgmPlayer, globalTarget)
                                lastReportedGlobalPosMs = globalTarget
                                onPositionChanged(globalTarget)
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
                            onClick = {
                                val currentGlobal = clipOffsetsMs.getOrElse(currentClipIndex) { 0L } + currentPositionMs
                                abLoopState = nextAbLoopState(abLoopState, currentGlobal)
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun buildPreviewMetaLabel(clip: PreviewClip): String {
    val cue = clip.transitionLabel.trim().ifBlank { "切" }
    return "镜${clip.shotNumber} · $cue · ${formatPlayerTimeMmSs(clip.trimStartMs)} 起 · 时间轴改动即时生效"
}
