package com.huangguo.drama.ui.theater

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import com.huangguo.drama.ui.components.HuangguoIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.huangguo.drama.domain.model.TheaterDramaItem
import com.huangguo.drama.domain.model.TheaterEpisodeItem
import com.huangguo.drama.ui.components.DanmakuOverlay
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerticalPlayerScreen(
    dramas: List<TheaterDramaItem>,
    allEpisodes: List<TheaterEpisodeItem>,
    readyVideoUris: Set<String>,
    initialDramaId: String?,
    initialEpisodeNumber: Int? = null,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onToggleFollow: (TheaterDramaItem) -> Unit,
    onToggleLikeEpisode: (TheaterEpisodeItem) -> Unit,
    onSendDanmaku: (TheaterEpisodeItem, String) -> Unit,
    onRecordWatch: (String, Int) -> Unit,
    onRemixToWorkbench: (TheaterDramaItem) -> Unit,
    onEnsureEpisodeReady: ((TheaterEpisodeItem) -> Unit)? = null,
    modifier: Modifier = Modifier,
    initialEpisodeIndex: Int? = null
) {
    val dramaMap = remember(dramas) { dramas.associateBy { it.id } }
    val feedItems = remember(allEpisodes, dramas, initialDramaId) {
        if (initialDramaId != null) {
            val targetEps = allEpisodes.filter { it.dramaId == initialDramaId }.sortedBy { it.episodeNumber }
            val otherEps = allEpisodes.filter { it.dramaId != initialDramaId }
            targetEps + otherEps
        } else {
            allEpisodes
        }
    }

    if (feedItems.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(HuangguoColors.ObsidianBg)
        ) {
            if (showBackButton) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(12.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(0x66000000))
                        .align(Alignment.TopStart)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回",
                        tint = Color.White
                    )
                }
            }
            Text(
                text = "暂无可播放剧集，请前往工作台生成短剧！",
                color = HuangguoColors.TextSecondary,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        return
    }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val initialPageIndex = remember(feedItems, initialDramaId, initialEpisodeNumber, initialEpisodeIndex) {
        resolveInitialPageIndex(
            feedItems = feedItems,
            initialDramaId = initialDramaId,
            initialEpisodeNumber = initialEpisodeNumber,
            initialEpisodeIndex = initialEpisodeIndex
        )
    }
    val pagerState = rememberPagerState(initialPage = initialPageIndex, pageCount = { feedItems.size })

    val exoPlayer = remember {
        runCatching {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
                playWhenReady = true
            }
        }.getOrNull()
    }

    var isPausedByUser by remember { mutableStateOf(false) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var danmakuEnabled by remember { mutableStateOf(true) }
    var showEpisodeSheet by remember { mutableStateOf(false) }
    var showDoubleTapHeart by remember { mutableStateOf(false) }
    var danmakuDraft by remember { mutableStateOf("") }
    var currentPosMs by remember { mutableLongStateOf(0L) }
    var totalDurMs by remember { mutableLongStateOf(1L) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var retryToken by remember { mutableIntStateOf(0) }

    // Track current settled episode & load into ExoPlayer once file is ready
    val safeSettledPage = pagerState.settledPage.coerceIn(0, feedItems.lastIndex)
    val currentEpisode = feedItems[safeSettledPage]
    val currentDrama = dramaMap[currentEpisode.dramaId]
    val currentUriValid = remember(currentEpisode.videoUri) {
        isValidPlayableUri(currentEpisode.videoUri)
    }
    val currentLocalFile = remember(currentEpisode.videoUri) {
        resolveLocalVideoFile(currentEpisode.videoUri)
    }
    val currentFileReady = remember(currentEpisode.videoUri, readyVideoUris, currentUriValid, retryToken) {
        val path = currentEpisode.videoUri.trim()
        val localReady = isReadableLocalVideoFile(currentLocalFile)
        currentUriValid && (currentLocalFile == null || localReady || path in readyVideoUris)
    }

    val latestPausedByUser by rememberUpdatedState(isPausedByUser)
    val latestFileReady by rememberUpdatedState(currentFileReady)
    val latestPlaybackError by rememberUpdatedState(playbackError)

    // Release ExoPlayer strictly when VerticalPlayerScreen leaves composition (decoupled from lifecycleOwner churn)
    DisposableEffect(exoPlayer) {
        val player = exoPlayer
        if (player == null) {
            playbackError = "播放器初始化失败，请重试"
            return@DisposableEffect onDispose {}
        }
        onDispose {
            runCatching { player.stop() }
            runCatching { player.clearMediaItems() }
            runCatching { player.release() }
        }
    }

    // Bind Player.Listener and Lifecycle observer independently from release
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val player = exoPlayer ?: return@DisposableEffect onDispose {}
        val playerListener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = error.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "视频解码或加载失败（错误码 ${error.errorCode}）"
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    playbackError = null
                }
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> runCatching { player.pause() }
                Lifecycle.Event.ON_RESUME -> {
                    if (!latestPausedByUser && latestFileReady && latestPlaybackError == null) {
                        runCatching { player.play() }
                    }
                }
                else -> Unit
            }
        }
        runCatching { player.addListener(playerListener) }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { player.removeListener(playerListener) }
        }
    }

    // Trigger on-demand synthesis for current episode and pre-warm next episode
    LaunchedEffect(safeSettledPage, feedItems.size, currentFileReady) {
        if (currentUriValid && !currentFileReady) {
            onEnsureEpisodeReady?.invoke(currentEpisode)
        }
        feedItems.getOrNull(safeSettledPage + 1)?.let { nextEp ->
            val nextPath = nextEp.videoUri.trim()
            val nextLocal = resolveLocalVideoFile(nextPath)
            if (nextLocal != null && !isReadableLocalVideoFile(nextLocal) && nextPath !in readyVideoUris) {
                onEnsureEpisodeReady?.invoke(nextEp)
            }
        }
    }

    LaunchedEffect(currentEpisode.id, currentFileReady, currentUriValid, retryToken) {
        currentPosMs = 0L
        totalDurMs = 1L
        onRecordWatch(currentEpisode.dramaId, currentEpisode.episodeNumber)
        val player = exoPlayer
        if (!currentUriValid) {
            runCatching { player?.stop() }
            runCatching { player?.clearMediaItems() }
            playbackError = "视频地址无效或缺失，请重新生成片源"
        } else if (currentLocalFile != null && !isReadableLocalVideoFile(currentLocalFile) &&
            (currentEpisode.videoUri.trim() in readyVideoUris || onEnsureEpisodeReady == null)
        ) {
            runCatching { player?.stop() }
            runCatching { player?.clearMediaItems() }
            playbackError = "本地成片文件不存在或已损坏"
        } else if (currentFileReady) {
            val localFile = currentLocalFile
            if (localFile != null && !isReadableLocalVideoFile(localFile)) {
                runCatching { player?.stop() }
                runCatching { player?.clearMediaItems() }
                playbackError = "本地成片文件不存在或已损坏"
            } else if (player == null) {
                playbackError = "播放器初始化失败，请重试"
            } else {
                val uri = buildPlayableMediaUri(currentEpisode.videoUri)
                if (uri == null) {
                    runCatching { player.stop() }
                    runCatching { player.clearMediaItems() }
                    playbackError = "视频地址无效或缺失，请重新生成片源"
                } else {
                    try {
                        playbackError = null
                        player.setMediaItem(MediaItem.fromUri(uri))
                        player.setPlaybackSpeed(playbackSpeed)
                        player.prepare()
                        isPausedByUser = false
                        player.playWhenReady = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (err: Exception) {
                        playbackError = err.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "本地视频加载异常，请重试"
                    }
                }
            }
        } else {
            playbackError = null
            runCatching { player?.stop() }
            runCatching { player?.clearMediaItems() }
        }
    }

    LaunchedEffect(exoPlayer) {
        val player = exoPlayer ?: return@LaunchedEffect
        while (isActive) {
            try {
                currentPosMs = player.currentPosition.coerceAtLeast(0L)
                totalDurMs = player.duration.coerceAtLeast(1L)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            delay(250L)
        }
    }

    LaunchedEffect(showDoubleTapHeart) {
        if (showDoubleTapHeart) {
            delay(750L)
            showDoubleTapHeart = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize()
        ) { pageIdx ->
            val ep = feedItems.getOrNull(pageIdx) ?: return@VerticalPager
            val drama = dramaMap[ep.dramaId]
            val isSettled = safeSettledPage == pageIdx
            val uriValid = isValidPlayableUri(ep.videoUri)
            val localFile = resolveLocalVideoFile(ep.videoUri)
            val localFileAvailable = localFile == null || isReadableLocalVideoFile(localFile)
            val fileExists = uriValid && (localFile == null || localFileAvailable || ep.videoUri.trim() in readyVideoUris)
            val missingLocalImmediate = uriValid && localFile != null && !localFileAvailable &&
                (ep.videoUri.trim() in readyVideoUris || onEnsureEpisodeReady == null)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(drama?.coverPaletteStart ?: 0xFFFFB800).copy(alpha = 0.25f),
                                Color(0xFF0A0B0F),
                                Color(drama?.coverPaletteEnd ?: 0xFFEA580C).copy(alpha = 0.22f)
                            )
                        )
                    )
                    .pointerInput(ep.id) {
                        detectTapGestures(
                            onTap = {
                                if (isSettled && exoPlayer != null) {
                                    isPausedByUser = !isPausedByUser
                                    runCatching {
                                        if (isPausedByUser) exoPlayer.pause() else exoPlayer.play()
                                    }
                                }
                            },
                            onDoubleTap = {
                                showDoubleTapHeart = true
                                if (!ep.isLiked) {
                                    onToggleLikeEpisode(ep)
                                }
                            }
                        )
                    }
            ) {
                if (isSettled && fileExists && localFileAvailable && playbackError == null && exoPlayer != null) {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                useController = false
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                player = exoPlayer
                            }
                        },
                        update = { view ->
                            if (view.player !== exoPlayer) {
                                view.player = exoPlayer
                            }
                        },
                        onRelease = { view ->
                            view.player = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (!uriValid || missingLocalImmediate || (isSettled && playbackError != null)) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 28.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xE6141620))
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 20.dp, vertical = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "视频暂无法播放",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = playbackError ?: if (missingLocalImmediate) "本地成片文件不存在或已损坏" else "视频地址无效，无法播放",
                            color = Color(0xFFFCA5A5),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "重试",
                                color = Color(0xFF1A1000),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(HuangguoColors.MangoGold)
                                    .clickable {
                                        playbackError = null
                                        retryToken++
                                        if (uriValid && !localFileAvailable) {
                                            onEnsureEpisodeReady?.invoke(ep)
                                        }
                                    }
                                    .padding(horizontal = 18.dp, vertical = 7.dp)
                            )
                            if (showBackButton) {
                                Text(
                                    text = "返回",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xFF232738))
                                        .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(14.dp))
                                        .clickable { onBack() }
                                        .padding(horizontal = 18.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (!fileExists) {
                            CircularProgressIndicator(color = HuangguoColors.MangoGold, modifier = Modifier.size(34.dp))
                            Spacer(modifier = Modifier.height(10.dp))
                            Text("正在合成竖屏片源...", color = HuangguoColors.TextSecondary, fontSize = 13.sp)
                        } else {
                            Text(drama?.title.orEmpty(), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                // Top & bottom contrast gradients
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .align(Alignment.TopCenter)
                        .background(Brush.verticalGradient(listOf(Color(0xAA000000), Color.Transparent)))
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(270.dp)
                        .align(Alignment.BottomCenter)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD806070A))))
                )

                // Danmaku track in upper-mid zone
                DanmakuOverlay(
                    comments = ep.danmakuList,
                    enabled = danmakuEnabled && isSettled,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 86.dp)
                        .height(108.dp)
                )

                // Center Play/Pause indicator
                AnimatedVisibility(
                    visible = isPausedByUser && isSettled,
                    enter = fadeIn() + scaleIn(),
                    exit = fadeOut() + scaleOut(),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(Color(0x88000000)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放",
                            tint = Color.White,
                            modifier = Modifier.size(42.dp)
                        )
                    }
                }

                // Double-tap Heart Burst
                AnimatedVisibility(
                    visible = showDoubleTapHeart && isSettled,
                    enter = scaleIn() + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Favorite,
                        contentDescription = null,
                        tint = HuangguoColors.CrimsonHot,
                        modifier = Modifier.size(92.dp)
                    )
                }

                // Top Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showBackButton) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x66000000))
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "返回",
                                    tint = Color.White
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = "黄果短剧 · 沉浸剧场",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    val displayModelLabel = ep.modelLabel.ifBlank {
                        drama?.modelBadge?.takeIf { it.isNotBlank() } ?: "AI短剧 · 9:16"
                    }
                    Text(
                        text = displayModelLabel,
                        color = HuangguoColors.MangoGold,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x99141004))
                            .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                // Right Side Action Rail
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(end = 12.dp, bottom = 92.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    PlayerActionIcon(
                        icon = Icons.Rounded.Favorite,
                        label = formatCount(ep.likesCount),
                        tint = if (ep.isLiked) HuangguoColors.CrimsonHot else Color.White,
                        onClick = { onToggleLikeEpisode(ep) }
                    )
                    PlayerActionIcon(
                        icon = if (drama?.isFollowed == true) HuangguoIcons.Bookmark else HuangguoIcons.BookmarkBorder,
                        label = if (drama?.isFollowed == true) "已追剧" else "追剧",
                        tint = if (drama?.isFollowed == true) HuangguoColors.MangoGold else Color.White,
                        onClick = { drama?.let(onToggleFollow) }
                    )
                    PlayerActionIcon(
                        icon = Icons.AutoMirrored.Rounded.List,
                        label = "选集",
                        tint = Color.White,
                        onClick = { showEpisodeSheet = true }
                    )
                    PlayerActionIcon(
                        icon = if (danmakuEnabled) HuangguoIcons.Subtitles else HuangguoIcons.SubtitlesOff,
                        label = if (danmakuEnabled) "弹幕开" else "弹幕关",
                        tint = if (danmakuEnabled) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                        onClick = { danmakuEnabled = !danmakuEnabled }
                    )
                    PlayerActionIcon(
                        icon = HuangguoIcons.Speed,
                        label = "${playbackSpeed}x",
                        tint = if (playbackSpeed != 1.0f) HuangguoColors.MangoGold else Color.White,
                        onClick = {
                            val speeds = listOf(1.0f, 1.25f, 1.5f, 2.0f, 0.75f)
                            val next = speeds[(speeds.indexOf(playbackSpeed) + 1) % speeds.size]
                            playbackSpeed = next
                            runCatching { exoPlayer?.setPlaybackSpeed(next) }
                        }
                    )
                    if (drama != null) {
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.MangoGradient)
                                .clickable { onRemixToWorkbench(drama) }
                                .padding(horizontal = 8.dp, vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = HuangguoIcons.AutoAwesome,
                                contentDescription = "AI二创",
                                tint = Color(0xFF1A1000),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "二创",
                                color = Color(0xFF1A1000),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }

                // Bottom-Left Metadata + Danmaku Input + Seek Bar
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(start = 14.dp, end = 78.dp, bottom = 14.dp)
                ) {
                    val safeEpNum = ep.episodeNumber.coerceAtLeast(1)
                    val safeTotalEps = (drama?.totalEpisodes ?: 10).coerceAtLeast(safeEpNum)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "@${drama?.title?.ifBlank { "黄果剧场" } ?: "黄果剧场"}",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "第${safeEpNum}/${safeTotalEps}集",
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0x991A1303))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    val episodeTitleDisplay = when {
                        ep.title.isBlank() -> "第${safeEpNum}集"
                        ep.title.contains("第${safeEpNum}集") -> ep.title
                        else -> "第${safeEpNum}集 · ${ep.title}"
                    }
                    val episodeSubtitleLine = if (ep.synopsis.isNotBlank()) {
                        "$episodeTitleDisplay · ${ep.synopsis}"
                    } else {
                        episodeTitleDisplay
                    }
                    Text(
                        text = episodeSubtitleLine,
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    // Inline Danmaku quick send bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                            .clip(RoundedCornerShape(17.dp))
                            .background(Color(0x7712141E))
                            .border(1.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(17.dp))
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (danmakuDraft.isEmpty()) {
                                Text("发一条弹幕吐槽剧情...", color = HuangguoColors.TextMuted, fontSize = 12.sp)
                            }
                            BasicTextField(
                                value = danmakuDraft,
                                onValueChange = { danmakuDraft = it },
                                singleLine = true,
                                cursorBrush = SolidColor(HuangguoColors.MangoGold),
                                textStyle = TextStyle(color = Color.White, fontSize = 12.sp),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        IconButton(
                            onClick = {
                                val trimmed = danmakuDraft.trim()
                                if (trimmed.isNotEmpty()) {
                                    onSendDanmaku(ep, trimmed)
                                    danmakuDraft = ""
                                    danmakuEnabled = true
                                } else {
                                    danmakuDraft = ""
                                }
                            },
                            modifier = Modifier.size(26.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = "发送弹幕",
                                tint = if (danmakuDraft.isNotBlank()) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Progress Seek Slider
                    if (isSettled) {
                        val fraction = (currentPosMs.toFloat() / totalDurMs.toFloat()).coerceIn(0f, 1f)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Slider(
                                value = fraction,
                                onValueChange = { frac ->
                                    val seekTo = (frac.coerceIn(0f, 1f) * totalDurMs).toLong().coerceIn(0L, totalDurMs)
                                    runCatching { exoPlayer?.seekTo(seekTo) }
                                },
                                colors = SliderDefaults.colors(
                                    thumbColor = HuangguoColors.MangoGold,
                                    activeTrackColor = HuangguoColors.MangoGold,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(22.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${formatTime(currentPosMs)}/${formatTime(totalDurMs)}",
                                color = Color.White.copy(alpha = 0.75f),
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }
    }

    // Episode Drawer Sheet
    if (showEpisodeSheet) {
        val dramaEpisodes = remember(allEpisodes, currentEpisode.dramaId) {
            allEpisodes.filter { it.dramaId == currentEpisode.dramaId }.sortedBy { it.episodeNumber }
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showEpisodeSheet = false },
            sheetState = sheetState,
            containerColor = HuangguoColors.SurfaceDark
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = currentDrama?.title ?: "选集列表",
                            color = HuangguoColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "已更新 ${dramaEpisodes.size} 集 · 上下滑动无缝切换",
                            color = HuangguoColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                    if (currentDrama != null) {
                        Text(
                            text = if (currentDrama.isFollowed) "已追剧" else "+ 追剧",
                            color = Color(0xFF1A1000),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(HuangguoColors.MangoGradient)
                                .clickable { onToggleFollow(currentDrama) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 28.dp)
                ) {
                    itemsIndexed(dramaEpisodes, key = { idx, item -> "${item.id}_$idx" }) { _, item ->
                        val active = item.id == currentEpisode.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Color(0xFF281E06) else HuangguoColors.SurfaceCard)
                                .border(
                                    1.dp,
                                    if (active) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle,
                                    RoundedCornerShape(12.dp)
                                )
                                .clickable {
                                    val targetIdx = feedItems.indexOfFirst { it.id == item.id }
                                    if (targetIdx in feedItems.indices) {
                                        scope.launch {
                                            try {
                                                pagerState.scrollToPage(targetIdx.coerceIn(0, feedItems.lastIndex))
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: Exception) {
                                            }
                                        }
                                    }
                                    showEpisodeSheet = false
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "E${item.episodeNumber}",
                                color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.width(38.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.title,
                                    color = if (active) HuangguoColors.MangoGold else HuangguoColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = item.synopsis,
                                    color = HuangguoColors.TextMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = if (active) HuangguoIcons.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (active) HuangguoColors.MangoGold else HuangguoColors.TextSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerActionIcon(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable { onClick() }
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Color(0x66000000)),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(24.dp))
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(text = label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}

internal fun resolveInitialPageIndex(
    feedItems: List<TheaterEpisodeItem>,
    initialDramaId: String?,
    initialEpisodeNumber: Int?,
    initialEpisodeIndex: Int? = null
): Int {
    if (feedItems.isEmpty()) return 0
    if (initialEpisodeIndex != null) {
        return initialEpisodeIndex.coerceIn(0, feedItems.lastIndex)
    }
    if (initialEpisodeNumber != null && initialEpisodeNumber > 0) {
        val matched = if (initialDramaId != null) {
            feedItems.indexOfFirst { it.dramaId == initialDramaId && it.episodeNumber == initialEpisodeNumber }
        } else {
            feedItems.indexOfFirst { it.episodeNumber == initialEpisodeNumber }
        }
        if (matched >= 0) {
            return matched.coerceIn(0, feedItems.lastIndex)
        }
    }
    return 0
}

private fun isReadableLocalVideoFile(file: File?): Boolean =
    file != null && file.isFile && file.exists() && file.length() > 0L

internal fun resolveLocalVideoFile(uri: String): File? {
    val trimmed = uri.trim()
    return when {
        trimmed.startsWith("/") && trimmed.length > 1 -> File(trimmed)
        trimmed.startsWith("file://", ignoreCase = true) -> {
            runCatching { Uri.parse(trimmed).path?.takeIf { it.isNotBlank() }?.let(::File) }.getOrNull()
        }
        else -> null
    }
}

internal fun buildPlayableMediaUri(uri: String): Uri? {
    val trimmed = uri.trim()
    if (!isValidPlayableUri(trimmed)) return null
    val localFile = resolveLocalVideoFile(trimmed)
    return if (localFile != null) {
        Uri.fromFile(localFile)
    } else {
        Uri.parse(trimmed)
    }
}

internal fun isValidPlayableUri(uri: String): Boolean {
    val trimmed = uri.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.startsWith("/")) return trimmed.length > 1
    if (trimmed.startsWith("file://", ignoreCase = true)) {
        return resolveLocalVideoFile(trimmed) != null
    }
    val hasValidScheme = trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("content://", ignoreCase = true) ||
        trimmed.startsWith("android.resource://", ignoreCase = true)
    if (!hasValidScheme) return false
    return trimmed.substringAfter("://", "").isNotBlank()
}

private fun formatCount(count: Int): String {
    val safe = count.coerceAtLeast(0)
    return when {
        safe >= 10000 -> String.format(Locale.US, "%.1f万", safe / 10000f)
        else -> safe.toString()
    }
}

private fun formatTime(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val m = totalSec / 60
    val s = totalSec % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}
