package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.geometry.Offset
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotImageSummary
import com.huangguo.drama.data.WebtoonBubblePlacement
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.parseWebtoonSfxList
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

internal enum class StoryboardViewMode(val label: String) {
    WALL("图墙"),
    WEBTOON_PREVIEW("条漫预演"),
    COMPACT("紧凑"),
    FULL("完整")
}

@Composable
internal fun StoryboardViewModeBar(
    totalCount: Int,
    completedCount: Int,
    failedCount: Int,
    viewMode: StoryboardViewMode,
    onSelectViewMode: (StoryboardViewMode) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val summary = buildString {
            append("$completedCount/$totalCount 镜已出图")
            if (failedCount > 0) append(" · 失败 $failedCount")
        }
        Text(
            text = summary,
            color = if (failedCount > 0) HuangguoColors.CrimsonHot else HuangguoColors.TextMuted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        StoryboardViewMode.entries.forEach { mode ->
            ChipButton(
                label = mode.label,
                selected = viewMode == mode,
                onClick = { onSelectViewMode(mode) }
            )
        }
    }
}

@Composable
internal fun StoryboardWallRow(
    rowShots: List<StoryboardShot>,
    columns: Int,
    lockedShotIds: Set<String>,
    unresolvedReviewShotIds: Set<String>,
    highlightedShotId: String?,
    multiSelectMode: Boolean,
    selection: Wave8StoryboardSelectionState,
    onClickShot: (StoryboardShot) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        rowShots.forEach { shot ->
            StoryboardWallTile(
                shot = shot,
                isLocked = shot.id in lockedShotIds,
                hasUnresolvedReview = shot.id in unresolvedReviewShotIds,
                isHighlighted = highlightedShotId == shot.id,
                multiSelectMode = multiSelectMode,
                isSelected = selection.isSelected(shot.id),
                onClick = { onClickShot(shot) },
                modifier = Modifier.weight(1f)
            )
        }
        val missing = columns - rowShots.size
        repeat(missing) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun StoryboardWallTile(
    shot: StoryboardShot,
    isLocked: Boolean,
    hasUnresolvedReview: Boolean,
    isHighlighted: Boolean,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
    val isBusy = shot.status == ShotStatus.QUEUED || shot.status == ShotStatus.SUBMITTING || shot.status == ShotStatus.POLLING || shot.status == ShotStatus.DOWNLOADING
    val isFailed = shot.status == ShotStatus.FAILED
    val borderColor = when {
        isSelected || isHighlighted -> HuangguoColors.MangoGold
        isFailed -> HuangguoColors.CrimsonHot.copy(alpha = 0.65f)
        hasUnresolvedReview -> HuangguoColors.FlameOrange.copy(alpha = 0.65f)
        else -> HuangguoColors.BorderSubtle
    }
    val borderWidth = if (isSelected || isHighlighted) 2.dp else 1.dp

    Box(
        modifier = modifier
            .aspectRatio(0.72f)
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceElevated)
            .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
    ) {
        if (hasKeyframe) {
            AsyncImage(
                model = File(shot.keyframeLocalPath),
                contentDescription = "镜 #${shot.shotIndex}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC1E1A16))
                        )
                    )
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 8.dp, end = 8.dp, top = 30.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = shot.visualPrompt.ifBlank { "待补充画面描述" },
                    color = HuangguoColors.TextSecondary,
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // Top-left shot number badge
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(5.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xB81E1A16))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(
                text = "#${shot.shotIndex}",
                color = Color.White,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }

        // Top-right status / multi-select badge
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (multiSelectMode) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) HuangguoColors.MangoGold else Color(0xA61E1A16))
                        .border(1.dp, Color.White, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = "已选中",
                            tint = Color.White,
                            modifier = Modifier.size(12.dp)
                        )
                    }
                }
            } else {
                if (isLocked) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(Color(0xB81E1A16))
                            .padding(horizontal = 4.dp, vertical = 1.dp)
                    ) {
                        Text("锁", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
                val dotColor = when {
                    isFailed -> HuangguoColors.CrimsonHot
                    isBusy -> HuangguoColors.MangoGold
                    hasUnresolvedReview -> HuangguoColors.FlameOrange
                    hasKeyframe -> HuangguoColors.EmeraldDone
                    else -> HuangguoColors.TextMuted
                }
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                        .border(1.dp, Color.White.copy(alpha = 0.9f), CircleShape)
                )
            }
        }

        // Bottom caption strip
        val caption = shot.dialogue.trim()
            .ifBlank { shot.narration.trim() }
            .ifBlank { shot.visualPrompt.trim() }
            .ifBlank { shot.scale.label }
        Text(
            text = if (isBusy) "生成中 ${shot.progressPercent}%..." else if (isFailed) "生成失败" else caption,
            color = when {
                hasKeyframe -> Color.White
                isFailed -> HuangguoColors.CrimsonHot
                else -> HuangguoColors.TextSecondary
            },
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 5.dp)
        )
    }
}

@Composable
internal fun StoryboardCompactShotRow(
    shot: StoryboardShot,
    isLocked: Boolean,
    hasUnresolvedReview: Boolean,
    isHighlighted: Boolean,
    multiSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
    val isBusy = shot.status == ShotStatus.QUEUED || shot.status == ShotStatus.SUBMITTING || shot.status == ShotStatus.POLLING || shot.status == ShotStatus.DOWNLOADING
    val isFailed = shot.status == ShotStatus.FAILED
    val borderColor = when {
        isSelected || isHighlighted -> HuangguoColors.MangoGold
        isFailed -> HuangguoColors.CrimsonHot.copy(alpha = 0.5f)
        else -> HuangguoColors.BorderSubtle
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected || isHighlighted) HuangguoColors.AccentSoftBg else HuangguoColors.SurfaceCard)
            .border(if (isSelected || isHighlighted) 1.5.dp else 1.dp, borderColor, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasKeyframe) {
            AsyncImage(
                model = File(shot.keyframeLocalPath),
                contentDescription = "镜 #${shot.shotIndex}",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(44.dp)
                    .height(60.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(8.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .width(44.dp)
                    .height(60.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(HuangguoColors.SurfaceElevated),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "#${shot.shotIndex}",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "镜 #${shot.shotIndex}",
                    color = HuangguoColors.MangoGold,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = shot.scale.label,
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
                val statusLabel = when {
                    isBusy -> "生成中 ${shot.progressPercent}%"
                    isFailed -> "失败"
                    hasKeyframe -> "已出图"
                    else -> "待出图"
                }
                val statusColor = when {
                    isBusy -> HuangguoColors.MangoGold
                    isFailed -> HuangguoColors.CrimsonHot
                    hasKeyframe -> HuangguoColors.EmeraldDone
                    else -> HuangguoColors.TextMuted
                }
                Text(
                    text = statusLabel,
                    color = statusColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold
                )
                if (isLocked) {
                    Text(
                        text = "已锁",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                if (hasUnresolvedReview) {
                    Text(
                        text = "待返修",
                        color = HuangguoColors.FlameOrange,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            val summary = shot.visualPrompt.ifBlank {
                shot.dialogue.ifBlank { shot.narration.ifBlank { "点击编辑分镜详情" } }
            }
            Text(
                text = summary,
                color = HuangguoColors.TextPrimary,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            val voiceLine = shot.dialogue.trim().ifBlank { shot.narration.trim() }
            if (voiceLine.isNotBlank() && voiceLine != summary) {
                Text(
                    text = voiceLine,
                    color = HuangguoColors.WarningInk,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (multiSelectMode) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
                    .border(1.dp, if (isSelected) HuangguoColors.MangoGold else HuangguoColors.BorderSubtle, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = "已选中",
                        tint = Color.White,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        } else {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "打开精修抽屉",
                tint = HuangguoColors.TextMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
internal fun StoryboardShotInspectorSheet(
    shot: StoryboardShot,
    currentPosition: Int,
    totalCount: Int,
    canGoPrev: Boolean,
    canGoNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    StudioBottomSheet(onDismiss = onDismiss, expandedWidth = true) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (canGoPrev) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface)
                        .clickable(enabled = canGoPrev, role = Role.Button, onClick = onPrev),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "上一镜",
                        tint = if (canGoPrev) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "单镜精修 · 镜 #${shot.shotIndex}",
                        color = HuangguoColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "第 ${currentPosition + 1} / $totalCount 镜",
                        color = HuangguoColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (canGoNext) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface)
                        .clickable(enabled = canGoNext, role = Role.Button, onClick = onNext),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "下一镜",
                        tint = if (canGoNext) HuangguoColors.TextPrimary else HuangguoColors.TextMuted.copy(alpha = 0.45f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭精修抽屉",
                        tint = HuangguoColors.TextSecondary
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
            ) {
                content()
            }
        }
    }
}


/**
 * 竖屏条漫连续滑动预演格：按格高节奏自动调整出血边距与呼吸留白，并叠加韩漫氛围气泡与拟声词（SFX）。
 */
@Composable
internal fun StoryboardWebtoonPreviewPanel(
    shot: StoryboardShot,
    chapterRevision: Int,
    loadSummary: (suspend (StoryboardShot) -> Result<ShotImageSummary>)?,
    isHighlighted: Boolean,
    onClick: () -> Unit,
    canQuickEdit: Boolean = false,
    onQuickUpdatePreview: ((WebtoonPanelRhythm?, WebtoonBubblePlacement?) -> Unit)? = null,
    onQuickSwitchCandidate: ((String) -> Unit)? = null,
    onQuickRefineFace: (() -> Unit)? = null,
    onQuickRegenerate: (() -> Unit)? = null,
    onQuickInsertEmotionAfter: (() -> Unit)? = null
) {
    var localRev by remember(shot.id) { mutableStateOf(0) }
    var showQuickBar by remember(shot.id) { mutableStateOf(false) }
    var summary by remember(shot.id, chapterRevision, localRev) { mutableStateOf<ShotImageSummary?>(null) }
    LaunchedEffect(shot.id, chapterRevision, localRev) {
        loadSummary?.invoke(shot)?.onSuccess { summary = it }
    }
    val rhythm = summary?.panelRhythm ?: WebtoonPanelRhythm.STANDARD
    val gutterTransition = summary?.gutterTransition ?: WebtoonGutterTransition.DEFAULT
    val gutterHeightMultiplier = summary?.gutterHeightMultiplier ?: 1.0f
    val compositeLayout = summary?.compositeLayout ?: WebtoonCompositeLayout.NONE
    val angle = summary?.cameraAngle ?: ShotCameraAngle.EYE_LEVEL
    val bubbleStyle = summary?.bubbleStyle ?: WebtoonBubbleStyle.STANDARD
    val bubblePlacement = summary?.bubblePlacement ?: WebtoonBubblePlacement.BOTTOM
    val sfxText = summary?.sfxText.orEmpty().trim()
    val hasKeyframe = shot.keyframeLocalPath.isNotBlank() && File(shot.keyframeLocalPath).exists()
    val horizontalPad = if (rhythm.fullBleed) 0.dp else 6.dp
    val baseGapDp = when (rhythm) {
        WebtoonPanelRhythm.COMPACT_BEAT -> 10f
        WebtoonPanelRhythm.STANDARD -> 22f
        WebtoonPanelRhythm.LONG_EMOTION -> 56f
        WebtoonPanelRhythm.FULL_BLEED_HERO -> 36f
    }
    val effectiveScale = (gutterTransition.heightMultiplier * gutterHeightMultiplier).coerceIn(0.35f, 3.6f)
    val bottomBreathingGap = (baseGapDp * effectiveScale).dp
    val aspect = when (rhythm) {
        WebtoonPanelRhythm.COMPACT_BEAT -> 0.88f
        WebtoonPanelRhythm.STANDARD -> 0.68f
        WebtoonPanelRhythm.LONG_EMOTION -> 0.56f
        WebtoonPanelRhythm.FULL_BLEED_HERO -> 0.58f
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect)
                .clip(RoundedCornerShape(if (rhythm.fullBleed) 4.dp else 10.dp))
                .background(Color(0xFF141318))
                .border(
                    width = if (isHighlighted) 2.dp else 0.5.dp,
                    color = if (isHighlighted) HuangguoColors.MangoGold else Color.White.copy(alpha = 0.08f),
                    shape = RoundedCornerShape(if (rhythm.fullBleed) 4.dp else 10.dp)
                )
                .clickable(role = Role.Button, onClick = onClick)
        ) {
            if (hasKeyframe) {
                AsyncImage(
                    model = File(shot.keyframeLocalPath),
                    contentDescription = "镜 #${shot.shotIndex}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "镜 #${shot.shotIndex} · 待出图",
                        color = HuangguoColors.MangoGold,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = shot.visualPrompt.ifBlank { "点击打开单镜检视抽屉" },
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Subtle top-left badge showing shot index + rhythm/angle/layout
            val metaText = buildString {
                append("#${shot.shotIndex}")
                if (angle != ShotCameraAngle.EYE_LEVEL) append(" · ${angle.label}")
                if (rhythm != WebtoonPanelRhythm.STANDARD) append(" · ${rhythm.shortBadge}")
                if (compositeLayout != WebtoonCompositeLayout.NONE) append(" · ${compositeLayout.shortBadge}")
            }
            if (compositeLayout == WebtoonCompositeLayout.SPLIT_VERTICAL_LR || compositeLayout == WebtoonCompositeLayout.DIAGONAL_SPLIT_LR) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (compositeLayout == WebtoonCompositeLayout.SPLIT_VERTICAL_LR) {
                        val x = size.width * 0.5f
                        drawLine(Color.White.copy(alpha = 0.85f), Offset(x, 0f), Offset(x, size.height), strokeWidth = 4f)
                    } else {
                        drawLine(Color.White.copy(alpha = 0.85f), Offset(size.width * 0.58f, 0f), Offset(size.width * 0.42f, size.height), strokeWidth = 4f)
                    }
                }
            } else if (compositeLayout == WebtoonCompositeLayout.INSET_BOTTOM_RIGHT || compositeLayout == WebtoonCompositeLayout.INSET_BOTTOM_LEFT) {
                Box(
                    modifier = Modifier
                        .align(if (compositeLayout == WebtoonCompositeLayout.INSET_BOTTOM_RIGHT) Alignment.BottomEnd else Alignment.BottomStart)
                        .padding(10.dp)
                        .fillMaxWidth(0.32f)
                        .aspectRatio(1.1f)
                        .background(Color.Black.copy(alpha = 0.25f))
                        .border(2.dp, Color.White.copy(alpha = 0.9f))
                )
            }
            Text(
                text = metaText,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )

            // Stylized Korean webtoon multi-SFX badges (top-right, staggered)
            val sfxItems = remember(sfxText) { parseWebtoonSfxList(sfxText) }
            if (sfxItems.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.End
                ) {
                    sfxItems.forEachIndexed { idx, sfx ->
                        Text(
                            text = sfx,
                            color = if (idx == 0) Color(0xFFFFD6E0) else Color(0xFFFFE6EE),
                            fontSize = if (idx == 0) 16.sp else 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            fontStyle = FontStyle.Italic,
                            modifier = Modifier
                                .padding(end = if (idx % 2 == 1) 14.dp else 0.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black.copy(alpha = 0.42f))
                                .padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            // Dialogue / narration / extra bubbles overlay honoring WebtoonBubblePlacement
            val hasDialogue = shot.dialogue.isNotBlank()
            val hasNarration = shot.narration.isNotBlank()
            val extraBubbles = summary?.extraBubbles.orEmpty().filter { it.text.isNotBlank() }
            if (hasDialogue || hasNarration || extraBubbles.isNotEmpty()) {
                val topNarration = hasNarration && bubblePlacement != WebtoonBubblePlacement.BOTTOM
                val topDialogue = hasDialogue && bubblePlacement != WebtoonBubblePlacement.BOTTOM
                val topExtras = if (bubblePlacement == WebtoonBubblePlacement.TOP) extraBubbles else emptyList()
                if (topNarration || topDialogue || topExtras.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, top = 36.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (topNarration) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.92f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                Color.Black.copy(alpha = 0.08f),
                                                Color(0xCC18151D),
                                                Color.Black.copy(alpha = 0.08f)
                                            )
                                        )
                                    )
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = shot.narration,
                                    color = Color.White.copy(alpha = 0.94f),
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (topDialogue) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (extraBubbles.isNotEmpty()) Arrangement.Start else Arrangement.Center
                            ) {
                                WebtoonPreviewBubblePill(text = shot.dialogue, style = bubbleStyle)
                            }
                        }
                        topExtras.forEachIndexed { idx, extra: WebtoonExtraBubble ->
                            val label = extra.speaker.trim().takeIf { it.isNotEmpty() }?.let { "$it：${extra.text.trim()}" } ?: extra.text.trim()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (idx % 2 == 0) Arrangement.End else Arrangement.Start
                            ) {
                                WebtoonPreviewBubblePill(text = label, style = extra.style)
                            }
                        }
                    }
                }
                val bottomNarration = hasNarration && bubblePlacement == WebtoonBubblePlacement.BOTTOM
                val bottomDialogue = hasDialogue && bubblePlacement == WebtoonBubblePlacement.BOTTOM
                val bottomExtras = if (bubblePlacement == WebtoonBubblePlacement.TOP) emptyList() else extraBubbles
                if (bottomNarration || bottomDialogue || bottomExtras.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (bottomNarration) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(0.92f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                Color.Black.copy(alpha = 0.08f),
                                                Color(0xCC18151D),
                                                Color.Black.copy(alpha = 0.08f)
                                            )
                                        )
                                    )
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = shot.narration,
                                    color = Color.White.copy(alpha = 0.94f),
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (bottomDialogue) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (extraBubbles.isNotEmpty()) Arrangement.Start else Arrangement.Center
                            ) {
                                WebtoonPreviewBubblePill(text = shot.dialogue, style = bubbleStyle)
                            }
                        }
                        bottomExtras.forEachIndexed { idx, extra: WebtoonExtraBubble ->
                            val label = extra.speaker.trim().takeIf { it.isNotEmpty() }?.let { "$it：${extra.text.trim()}" } ?: extra.text.trim()
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = if (idx % 2 == 0) Arrangement.End else Arrangement.Start
                            ) {
                                WebtoonPreviewBubblePill(text = label, style = extra.style)
                            }
                        }
                    }
                }
            }
            if (canQuickEdit && (onQuickUpdatePreview != null || onQuickRefineFace != null || onQuickRegenerate != null)) {
                Text(
                    text = if (showQuickBar) "收起微调" else "微调",
                    color = Color(0xFF1A1408),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(HuangguoColors.MangoGold.copy(alpha = 0.92f))
                        .clickable { showQuickBar = !showQuickBar }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }
        if (showQuickBar && canQuickEdit) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF1D1B24))
                    .border(0.5.dp, HuangguoColors.MangoGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (onQuickUpdatePreview != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("格高:", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        WebtoonPanelRhythm.entries.forEach { r ->
                            ChipButton(label = r.shortBadge, selected = rhythm == r) {
                                onQuickUpdatePreview(r, null)
                                summary = summary?.copy(panelRhythm = r)
                                localRev++
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("气泡:", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        WebtoonBubblePlacement.entries.forEach { p ->
                            ChipButton(label = p.label, selected = bubblePlacement == p) {
                                onQuickUpdatePreview(null, p)
                                summary = summary?.copy(bubblePlacement = p)
                                localRev++
                            }
                        }
                    }
                }
                val history = summary?.keyframeHistory.orEmpty().filter { File(it).exists() }
                if (history.isNotEmpty() && onQuickSwitchCandidate != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("候选:", color = HuangguoColors.TextMuted, fontSize = 11.sp)
                        history.take(5).forEachIndexed { idx, path ->
                            AsyncImage(
                                model = File(path),
                                contentDescription = "候选图${idx + 1}",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .border(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                                    .clickable {
                                        onQuickSwitchCandidate(path)
                                        localRev++
                                    }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (hasKeyframe && onQuickRefineFace != null) {
                        ChipButton(label = "一键修脸", selected = false) { onQuickRefineFace() }
                    }
                    if (onQuickRegenerate != null) {
                        ChipButton(label = "重绘本镜", selected = false) { onQuickRegenerate() }
                    }
                    if (onQuickInsertEmotionAfter != null) {
                        ChipButton(label = "+插情绪特写", selected = false) { onQuickInsertEmotionAfter() }
                    }
                    ChipButton(label = "完整检视", selected = false) { onClick() }
                }
            }
        }
        if (gutterTransition.isDarkOrMist) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(bottomBreathingGap)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(gutterTransition.topColorHex),
                                Color(gutterTransition.bottomColorHex)
                            )
                        )
                    )
            )
        } else {
            Spacer(modifier = Modifier.height(bottomBreathingGap))
        }
    }
}

@Composable
private fun WebtoonPreviewBubblePill(
    text: String,
    style: WebtoonBubbleStyle
) {
    when (style) {
        WebtoonBubbleStyle.STANDARD -> {
            Text(
                text = text,
                color = Color(0xFF1A1A1A),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.94f))
                    .border(1.dp, Color(0x26000000), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            )
        }
        WebtoonBubbleStyle.WHISPER_FLOATING -> {
            Text(
                text = text,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 11.sp,
                fontStyle = FontStyle.Italic,
                lineHeight = 15.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.34f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
        WebtoonBubbleStyle.MONOLOGUE_GRADIENT -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.88f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xB81E1A26), Color(0x8A1E1A26))
                        )
                    )
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            ) {
                Text(
                    text = text,
                    color = Color(0xFFF6ECF2),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        WebtoonBubbleStyle.TREMBLING_EMOTION -> {
            Text(
                text = text,
                color = Color(0xFF2B1218),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 17.sp,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xF5FFF5F7))
                    .border(1.5.dp, Color(0xFFD94A68), RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
            )
        }
    }
}
