@file:Suppress("UnsafeOptInUsageError")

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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Icon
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
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.ui.PlayerView
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.resolveVoiceDuckedBgmGain
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import com.huangguo.drama.media.EpisodeAudioMixPipeline
import com.huangguo.drama.media.EpisodeMediaComposer
import com.huangguo.drama.media.EpisodeSubtitleWatermarkRenderer
import com.huangguo.drama.media.speechWindows
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

private val PORTRAIT_PREVIEW_MAX_HEIGHT = 260.dp
private const val SEEK_STEP_MS = 5_000L
internal const val FRAME_STEP_MS = 40L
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

internal data class PreviewAudioTiming(
    val hasVoiceAudio: Boolean,
    val leadingSilenceMs: Long,
    val trailingSilenceMs: Long,
    val audioStartMs: Long,
    val audioEndMs: Long
)

internal fun resolvePreviewClipDurationMs(clip: PreviewClip): Long {
    return when {
        clip.trimEndMs > clip.trimStartMs -> clip.trimEndMs - clip.trimStartMs
        clip.durationMs > clip.trimStartMs -> clip.durationMs - clip.trimStartMs
        clip.audioDurationMs > 0L -> clip.audioDurationMs
        else -> 0L
    }.coerceAtLeast(0L)
}

internal fun resolvePlaylistSeekTarget(
    clipDurationsMs: List<Long>,
    targetGlobalMs: Long
): Pair<Int, Long> {
    if (clipDurationsMs.isEmpty()) return 0 to 0L
    val safeTarget = targetGlobalMs.coerceAtLeast(0L)
    var accMs = 0L
    clipDurationsMs.forEachIndexed { index, rawDur ->
        val dur = rawDur.coerceAtLeast(0L)
        val endMs = accMs + dur
        if (safeTarget < endMs || index == clipDurationsMs.lastIndex) {
            val localMs = (safeTarget - accMs).coerceIn(0L, dur.coerceAtLeast(0L))
            return index to localMs
        }
        accMs = endMs
    }
    return clipDurationsMs.lastIndex to clipDurationsMs.last().coerceAtLeast(0L)
}

internal fun resolvePreviewAudioTiming(clip: PreviewClip): PreviewAudioTiming {
    val clipDurationMs = resolvePreviewClipDurationMs(clip)
    val offsetMs = clip.audioOffsetMs
    val leadingSilenceMs = offsetMs.coerceAtLeast(0L).let { offset ->
        if (clipDurationMs > 0L) offset.coerceAtMost(clipDurationMs) else offset
    }
    val audioStartMs = (-offsetMs).coerceAtLeast(0L)
    val availableVoiceMs = if (clip.audioDurationMs > 0L) {
        (clip.audioDurationMs - audioStartMs).coerceAtLeast(0L)
    } else {
        Long.MAX_VALUE
    }
    val desiredVoiceMs = if (clipDurationMs > 0L) {
        (clipDurationMs - leadingSilenceMs).coerceAtLeast(0L)
    } else {
        if (availableVoiceMs == Long.MAX_VALUE) 0L else availableVoiceMs
    }
    val hasVoiceAudio = clip.hasPlayableAudio() &&
        availableVoiceMs > 0L &&
        (clipDurationMs <= 0L || desiredVoiceMs > 0L)
    val audioEndMs = if (hasVoiceAudio) {
        val naturalEndMs = audioStartMs + desiredVoiceMs
        if (clip.audioDurationMs > 0L) {
            naturalEndMs.coerceAtMost(clip.audioDurationMs)
        } else {
            naturalEndMs
        }
    } else {
        0L
    }
    val trailingSilenceMs = if (clipDurationMs > 0L) {
        val voiceMs = if (hasVoiceAudio) audioEndMs - audioStartMs else 0L
        (clipDurationMs - leadingSilenceMs - voiceMs).coerceAtLeast(0L)
    } else {
        0L
    }
    return PreviewAudioTiming(
        hasVoiceAudio = hasVoiceAudio,
        leadingSilenceMs = leadingSilenceMs,
        trailingSilenceMs = trailingSilenceMs,
        audioStartMs = audioStartMs,
        audioEndMs = audioEndMs
    )
}

internal fun resolvePreviewBgmGain(baseVolume: Float, hasVoice: Boolean): Float {
    val base = baseVolume.coerceIn(0f, 1f)
    if (base <= 0f) return 0f
    return if (hasVoice) {
        resolveVoiceDuckedBgmGain(base)
    } else {
        base
    }
}

internal fun formatPreviewBgmPercent(volume: Float): String {
    return String.format(Locale.US, "%.0f%%", volume.coerceIn(0f, 1f) * 100f)
}

private data class CachedPreviewFileState(
    val exists: Boolean,
    val sizeBytes: Long
)

internal enum class PreviewAudioSourceStrategy {
    NONE,
    SINGLE_SILENCE,
    SINGLE_AUDIO_CLIP
}

internal data class PreviewAudioSourcePlan(
    val strategy: PreviewAudioSourceStrategy,
    val periodCount: Int,
    val silenceDurationMs: Long = 0L,
    val audioStartMs: Long = 0L,
    val audioEndMs: Long = 0L,
    val leadingSilenceMs: Long = 0L
)

/**
 * 为 [MergingMediaSource] 生成严格单周期（periodCount <= 1）的音频源方案。
 *
 * ExoPlayer/Media3 的 [MergingMediaSource] 要求所有子源周期数完全一致；
 * 视频源为单周期媒体源（通过 [DefaultMediaSourceFactory] 支持裁剪），若音频侧传入多周期 `ConcatenatingMediaSource`
 * 会抛出 `IllegalMergeException(REASON_PERIOD_COUNT_MISMATCH)`。
 * 正偏移先写入同一 WAV，避免增加播放周期。
 */
internal fun resolveSinglePeriodPreviewAudioPlan(clip: PreviewClip): PreviewAudioSourcePlan {
    if (!clip.hasPlayableAudio() || clip.audioFile == null) {
        return PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.NONE,
            periodCount = 0
        )
    }
    val timing = resolvePreviewAudioTiming(clip)
    if (timing.hasVoiceAudio) {
        val resolvedAudioEndMs = timing.audioEndMs + timing.leadingSilenceMs
        return PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP,
            periodCount = 1,
            audioStartMs = timing.audioStartMs,
            audioEndMs = resolvedAudioEndMs,
            leadingSilenceMs = timing.leadingSilenceMs
        )
    }
    val silenceMs = (timing.leadingSilenceMs + timing.trailingSilenceMs).coerceAtLeast(0L)
    return if (silenceMs > 0L) {
        PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.SINGLE_SILENCE,
            periodCount = 1,
            silenceDurationMs = silenceMs
        )
    } else {
        PreviewAudioSourcePlan(
            strategy = PreviewAudioSourceStrategy.NONE,
            periodCount = 0
        )
    }
}

private fun buildPreviewVideoItem(clip: PreviewClip): MediaItem? {
    val videoFile = clip.videoFile ?: return null
    val builder = MediaItem.Builder().setUri(Uri.fromFile(videoFile))
    if (clip.trimStartMs > 0L || clip.trimEndMs > 0L) {
        builder.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(clip.trimStartMs.coerceAtLeast(0L))
                .apply {
                    if (clip.trimEndMs > clip.trimStartMs) setEndPositionMs(clip.trimEndMs)
                }
                .build()
        )
    }
    return builder.build()
}

private fun buildPreviewAudioItem(
    clip: PreviewClip,
    audioStartMs: Long,
    audioEndMs: Long
): MediaItem? {
    val audioFile = clip.audioFile ?: return null
    val builder = MediaItem.Builder().setUri(Uri.fromFile(audioFile))
    if (audioStartMs > 0L || audioEndMs > audioStartMs) {
        builder.setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder()
                .setStartPositionMs(audioStartMs)
                .apply { if (audioEndMs > audioStartMs) setEndPositionMs(audioEndMs) }
                .build()
        )
    }
    return builder.build()
}

private fun buildPreviewAudioSource(
    factory: MediaSource.Factory,
    clip: PreviewClip,
    plan: PreviewAudioSourcePlan
): MediaSource? {
    return when (plan.strategy) {
        PreviewAudioSourceStrategy.NONE -> null
        PreviewAudioSourceStrategy.SINGLE_SILENCE -> {
            SilenceMediaSource(plan.silenceDurationMs * 1000L)
        }
        PreviewAudioSourceStrategy.SINGLE_AUDIO_CLIP -> {
            val audioItem = buildPreviewAudioItem(clip, plan.audioStartMs, plan.audioEndMs) ?: return null
            factory.createMediaSource(audioItem)
        }
    }
}

private fun seekLoopingPlayer(player: Player?, playlistPositionMs: Long) {
    val durationMs = runCatching { player?.duration ?: 0L }.getOrDefault(0L)
    val targetMs = if (durationMs > 0L) playlistPositionMs.mod(durationMs) else playlistPositionMs
    runCatching { player?.seekTo(targetMs.coerceAtLeast(0L)) }
}

@Composable
private fun PreviewSubtitleOverlay(clip: PreviewClip, positionMs: Long) {
    var cues by remember(clip) { mutableStateOf<List<EpisodeMediaComposer.TimedSubtitleCue>?>(null) }
    LaunchedEffect(clip) {
        cues = withContext(Dispatchers.IO) {
            val windows = speechWindows(clip.audioFile, clip.audioOffsetMs)
            if (windows.isEmpty()) null else EpisodeSubtitleWatermarkRenderer.buildSegmentSubtitleCues(
                clip.narration, clip.dialogue, resolvePreviewClipDurationMs(clip), clip.speakerName, speech = windows)
        }
    }
    cues?.let { timed ->
        val cue = timed.firstOrNull { positionMs >= it.startMs && positionMs < it.endMs } ?: return
        PreviewSubtitleTextOverlay(listOf(cue.speakerName, cue.text).filter(String::isNotBlank).joinToString("："))
        return
    }
    val subtitle = listOf(clip.speakerName.trim(), clip.dialogue.trim(), clip.narration.trim())
        .filter { it.isNotBlank() }
        .joinToString("：")
    PreviewSubtitleTextOverlay(subtitleText = subtitle)
}

@Composable
private fun PreviewSubtitleTextOverlay(subtitleText: String) {
    val normalized = subtitleText.trim()
    if (normalized.isBlank()) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 16.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Text(
            text = normalized,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0x99000000))
                .padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

private fun buildPreviewMetaLabel(clip: PreviewClip): String {
    val cue = clip.transitionLabel.trim().ifBlank { "切" }
    return "镜${clip.shotNumber} · $cue · ${formatPlayerTimeMmSs(clip.trimStartMs)} 起 · 时间轴改动即时生效"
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

@Composable
private fun InlineQuickReviewNoteBar(
    shotLabel: String,
    onSave: (ReviewIssueTag, String) -> Unit,
    onCancel: () -> Unit
) {
    var selectedTag by remember { mutableStateOf(ReviewIssueTag.entries.first()) }
    var commentDraft by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "快捷审片批注 · $shotLabel",
                color = HuangguoColors.TextPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "取消",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                modifier = Modifier.clickable(onClick = onCancel)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReviewIssueTag.entries.forEach { tag ->
                MinimalControlChip(
                    label = tag.label,
                    icon = null,
                    isActive = selectedTag == tag,
                    onClick = { selectedTag = tag }
                )
            }
        }
        OutlinedTextField(
            value = commentDraft,
            onValueChange = { commentDraft = it },
            placeholder = { Text("简短记录返修意见（如：第2秒口型偏慢）", fontSize = 11.5.sp) },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = HuangguoColors.MangoGold,
                unfocusedBorderColor = HuangguoColors.BorderSubtle,
                focusedTextColor = HuangguoColors.TextPrimary,
                unfocusedTextColor = HuangguoColors.TextPrimary,
                focusedContainerColor = HuangguoColors.InsetSurface,
                unfocusedContainerColor = HuangguoColors.InsetSurface
            ),
            modifier = Modifier.fillMaxWidth()
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            MinimalControlChip(
                label = "保存批注",
                icon = null,
                isActive = true,
                onClick = {
                    val trimmed = commentDraft.trim().ifBlank { selectedTag.label }
                    onSave(selectedTag, trimmed)
                    commentDraft = ""
                }
            )
        }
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

@Composable
private fun ReviewNoteTimelineRow(
    reviewNotes: List<ShotReviewNote>,
    onJumpToTimestamp: (Long) -> Unit
) {
    val timestampedNotes = remember(reviewNotes) {
        reviewNotes.filter { it.timestampMs >= 0L }.sortedBy { it.timestampMs }
    }
    if (timestampedNotes.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "批注定位",
            color = HuangguoColors.TextMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium
        )
        timestampedNotes.forEach { note ->
            MinimalControlChip(
                label = "${formatPlayerTimeMmSs(note.timestampMs)} · ${note.tag.label}",
                icon = null,
                isActive = !note.resolved,
                onClick = { onJumpToTimestamp(note.timestampMs) }
            )
        }
    }
}

internal data class AbLoopState(
    val loopStartMs: Long? = null,
    val loopEndMs: Long? = null
) {
    val isActive: Boolean
        get() = loopStartMs != null && loopEndMs != null && loopEndMs > loopStartMs

    val hasOnlyStart: Boolean
        get() = loopStartMs != null && loopEndMs == null
}

internal fun computeFrameStepMs(
    currentMs: Long,
    deltaMs: Long,
    durationMs: Long
): Long {
    val safeCurrent = currentMs.coerceAtLeast(0L)
    val raw = safeCurrent + deltaMs
    return if (durationMs > 0L) {
        raw.coerceIn(0L, durationMs)
    } else {
        raw.coerceAtLeast(0L)
    }
}

internal fun formatPreciseTimecodeMs(timeMs: Long): String {
    val safeMs = timeMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val millis = safeMs % 1000L
    return String.format(Locale.US, "%02d:%02d.%03d", minutes, seconds, millis)
}

internal fun nextAbLoopState(
    current: AbLoopState,
    currentPositionMs: Long
): AbLoopState {
    val pos = currentPositionMs.coerceAtLeast(0L)
    val start = current.loopStartMs
    val end = current.loopEndMs
    return when {
        start == null -> AbLoopState(loopStartMs = pos, loopEndMs = null)
        end == null -> when {
            pos > start -> AbLoopState(loopStartMs = start, loopEndMs = pos)
            pos < start -> AbLoopState(loopStartMs = pos, loopEndMs = start)
            else -> AbLoopState(loopStartMs = start, loopEndMs = start + FRAME_STEP_MS)
        }
        else -> AbLoopState(loopStartMs = null, loopEndMs = null)
    }
}

internal data class ResolvedActiveShotContext(
    val shotId: String,
    val subtitleText: String,
    val shotStartOffsetMs: Long,
    val shotTrimStartMs: Long
)

internal data class PreviewClipTimelineEntry(
    val clip: PreviewClip,
    val startOffsetMs: Long,
    val endOffsetMs: Long,
    val subtitleText: String
)

internal fun buildPreviewClipTimelineEntries(
    clips: List<PreviewClip>
): List<PreviewClipTimelineEntry> {
    if (clips.isEmpty()) return emptyList()
    var cursorMs = 0L
    return clips.map { clip ->
        val durationMs = resolvePreviewClipDurationMs(clip).coerceAtLeast(0L)
        val startMs = cursorMs
        val endMs = startMs + durationMs
        cursorMs = endMs
        val clipSubtitle = listOf(clip.speakerName.trim(), clip.dialogue.trim(), clip.narration.trim())
            .filter { it.isNotBlank() }
            .joinToString("：")
        PreviewClipTimelineEntry(
            clip = clip,
            startOffsetMs = startMs,
            endOffsetMs = endMs,
            subtitleText = clipSubtitle
        )
    }
}

internal fun resolveActiveShotFromTimelineEntries(
    timelineEntries: List<PreviewClipTimelineEntry>,
    episodePositionMs: Long,
    fallbackShotId: String = "",
    fallbackSubtitleText: String = "",
    fallbackShotStartOffsetMs: Long = 0L,
    fallbackShotTrimStartMs: Long = 0L
): ResolvedActiveShotContext {
    if (timelineEntries.isEmpty()) {
        return ResolvedActiveShotContext(
            shotId = fallbackShotId,
            subtitleText = fallbackSubtitleText.trim(),
            shotStartOffsetMs = fallbackShotStartOffsetMs.coerceAtLeast(0L),
            shotTrimStartMs = fallbackShotTrimStartMs.coerceAtLeast(0L)
        )
    }
    val safePos = episodePositionMs.coerceAtLeast(0L)
    var low = 0
    var high = timelineEntries.lastIndex
    var matchedIndex = timelineEntries.lastIndex
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (safePos < timelineEntries[mid].endOffsetMs) {
            matchedIndex = mid
            high = mid - 1
        } else {
            low = mid + 1
        }
    }
    val entry = timelineEntries[matchedIndex]
    return ResolvedActiveShotContext(
        shotId = entry.clip.shotId.ifBlank { fallbackShotId },
        subtitleText = entry.subtitleText.ifBlank { fallbackSubtitleText.trim() },
        shotStartOffsetMs = entry.startOffsetMs,
        shotTrimStartMs = entry.clip.trimStartMs.coerceAtLeast(0L)
    )
}

internal fun resolveActiveShotAtEpisodePosition(
    clips: List<PreviewClip>,
    episodePositionMs: Long,
    fallbackShotId: String = "",
    fallbackSubtitleText: String = "",
    fallbackShotStartOffsetMs: Long = 0L,
    fallbackShotTrimStartMs: Long = 0L
): ResolvedActiveShotContext = resolveActiveShotFromTimelineEntries(
    timelineEntries = buildPreviewClipTimelineEntries(clips),
    episodePositionMs = episodePositionMs,
    fallbackShotId = fallbackShotId,
    fallbackSubtitleText = fallbackSubtitleText,
    fallbackShotStartOffsetMs = fallbackShotStartOffsetMs,
    fallbackShotTrimStartMs = fallbackShotTrimStartMs
)

internal fun resolveShotLocalFrameTimestampMs(
    episodePositionMs: Long,
    shotStartOffsetMs: Long,
    shotTrimStartMs: Long = 0L
): Long {
    val shotLocalOffsetMs = (episodePositionMs.coerceAtLeast(0L) - shotStartOffsetMs.coerceAtLeast(0L))
        .coerceAtLeast(0L)
    return resolveSourceFrameTimestampMs(shotTrimStartMs, shotLocalOffsetMs)
}

internal fun resolveSourceFrameTimestampMs(
    trimStartMs: Long,
    currentPositionMs: Long
): Long = trimStartMs.coerceAtLeast(0L) + currentPositionMs.coerceAtLeast(0L)

private fun formatAbLoopLabel(state: AbLoopState): String {
    val start = state.loopStartMs
    val end = state.loopEndMs
    return when {
        start != null && end != null && end > start ->
            "A-B ${formatPlayerTimeMmSs(start)}-${formatPlayerTimeMmSs(end)}"
        start != null ->
            "A:${formatPlayerTimeMmSs(start)} · 设B"
        else -> "A-B"
    }
}
