package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.ui.components.StudioBottomSheet
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

internal enum class StoryboardViewMode(val label: String) {
    WALL("图墙"),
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
