package com.huangguo.drama.ui.components

import android.net.Uri
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.huangguo.drama.domain.model.DanmakuComment
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun MangoGradientButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null
) {
    val bgBrush = if (enabled) {
        HuangguoColors.MangoGradient
    } else {
        Brush.linearGradient(listOf(HuangguoColors.SurfaceElevated, HuangguoColors.SurfaceElevated))
    }
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(bgBrush)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            icon()
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = if (enabled) Color.White else HuangguoColors.TextMuted,
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal fun resolveValidCoverModel(coverUri: String?): Any? {
    val trimmed = coverUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return when {
        trimmed.startsWith("/") -> {
            val file = File(trimmed)
            if (file.isFile && file.exists() && file.length() > 0L) file else null
        }

        trimmed.startsWith("file://", ignoreCase = true) -> {
            val path = runCatching { Uri.parse(trimmed).path }.getOrNull()?.takeIf { it.isNotBlank() }
                ?: return null
            val file = File(path)
            if (file.isFile && file.exists() && file.length() > 0L) file else null
        }

        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("android.resource://", ignoreCase = true) -> {
            val remainder = trimmed.substringAfter("://", "")
            if (remainder.isNotBlank()) trimmed else null
        }

        else -> null
    }
}

internal suspend fun resolveValidCoverModelOnIo(coverUri: String?): Any? {
    val trimmed = coverUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null
    return if (trimmed.startsWith("/") || trimmed.startsWith("file://", ignoreCase = true)) {
        withContext(Dispatchers.IO) { resolveValidCoverModel(trimmed) }
    } else {
        resolveValidCoverModel(trimmed)
    }
}

@Composable
fun DramaPosterArtwork(
    title: String,
    modelBadge: String,
    episodeLabel: String,
    rating: Float,
    colorStart: Long,
    colorEnd: Long,
    rankNumber: Int? = null,
    isUserCreated: Boolean = false,
    isFollowed: Boolean = false,
    onToggleFollow: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    coverUri: String? = null
) {
    val startCol = if (colorStart == 0L) HuangguoColors.MangoGold else Color(colorStart)
    val endCol = if (colorEnd == 0L) HuangguoColors.FlameOrange else Color(colorEnd)
    val initialCoverModel = remember(coverUri) {
        val trimmed = coverUri?.trim().orEmpty()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("content://", ignoreCase = true) ||
            trimmed.startsWith("android.resource://", ignoreCase = true)
        ) {
            resolveValidCoverModel(trimmed)
        } else {
            null
        }
    }
    var validCoverModel by remember(coverUri) { mutableStateOf<Any?>(initialCoverModel) }
    LaunchedEffect(coverUri) {
        validCoverModel = resolveValidCoverModelOnIo(coverUri)
    }
    val safeTitle = title.ifBlank { "未命名短剧" }
    val safeModelBadge = modelBadge.ifBlank { "AI短剧" }
    val safeRating = if (rating.isFinite()) rating.coerceIn(0f, 10f) else 0f
    val ratingText = String.format(Locale.US, "%.1f分", safeRating)

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(
                        startCol.copy(alpha = 0.85f),
                        endCol.copy(alpha = 0.92f),
                        Color(0xFF0B0D14)
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
    ) {
        // Stylized cinema silhouette & spotlight artwork (always serves as fallback backdrop)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.25f), Color.Transparent),
                    center = Offset(size.width * 0.72f, size.height * 0.22f),
                    radius = size.width * 0.65f
                ),
                center = Offset(size.width * 0.72f, size.height * 0.22f),
                radius = size.width * 0.65f
            )
            // Abstract film frame lines
            drawCircle(
                color = Color.White.copy(alpha = 0.14f),
                radius = size.width * 0.28f,
                center = Offset(size.width * 0.5f, size.height * 0.42f),
                style = Stroke(width = 2.5f)
            )
            drawCircle(
                color = Color(0xCC0C0E16),
                radius = size.width * 0.14f,
                center = Offset(size.width * 0.5f, size.height * 0.36f)
            )
        }

        if (validCoverModel != null) {
            AsyncImage(
                model = validCoverModel,
                contentDescription = safeTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Bottom dark scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(HuangguoColors.DarkScrimBottom)
        )

        // Top Left Rank or User badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                rankNumber != null && rankNumber in 1..3 -> {
                    val rankColor = when (rankNumber) {
                        1 -> HuangguoColors.MangoGold
                        2 -> Color(0xFFE2E8F0)
                        else -> Color(0xFFFB923C)
                    }
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xCC0A0B0F))
                            .border(1.dp, rankColor.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.Whatshot,
                            contentDescription = null,
                            tint = rankColor,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = "TOP $rankNumber",
                            color = rankColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }

                isUserCreated -> {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(HuangguoColors.MangoGold)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = HuangguoIcons.AutoAwesome,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(modifier = Modifier.width(2.dp))
                        Text(
                            text = "工作台新作",
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                else -> Spacer(modifier = Modifier.width(1.dp))
            }

            if (onToggleFollow != null) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(0x990A0B0F))
                        .clickable { onToggleFollow() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isFollowed) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "追剧",
                        tint = if (isFollowed) HuangguoColors.CrimsonHot else Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }

        // Center subtle play emblem
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(38.dp)
                .clip(CircleShape)
                .background(Color(0x66000000))
                .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.PlayArrow,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(22.dp)
            )
        }

        // Bottom metadata
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = safeModelBadge,
                    color = HuangguoColors.MangoGold,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC181204))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
                Text(
                    text = ratingText,
                    color = HuangguoColors.WarningInk,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = safeTitle,
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = episodeLabel,
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun ShotStatusBadge(status: ShotStatus, progressPercent: Int) {
    val clampedProgress = progressPercent.coerceIn(0, 100)
    val (bg, fg, label) = when (status) {
        ShotStatus.DRAFT -> Triple(HuangguoColors.SurfaceElevated, HuangguoColors.TextSecondary, "待生成")
        ShotStatus.QUEUED -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "排队中")
        ShotStatus.SUBMITTING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "提交任务")
        ShotStatus.POLLING -> Triple(HuangguoColors.InfoSoftBg, HuangguoColors.SkyProcessing, "渲染中 ${clampedProgress}%")
        ShotStatus.DOWNLOADING -> Triple(HuangguoColors.AccentSoftBg, HuangguoColors.MangoGold, "下载成片")
        ShotStatus.COMPLETED -> Triple(HuangguoColors.SuccessSoftBg, HuangguoColors.EmeraldDone, "已成片")
        ShotStatus.FAILED -> Triple(HuangguoColors.ErrorSoftBg, HuangguoColors.ErrorInk, "失败")
    }
    Text(
        text = label,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
fun DanmakuOverlay(
    comments: List<DanmakuComment>,
    enabled: Boolean,
    modifier: Modifier = Modifier
) {
    val validComments = remember(comments) {
        comments.filter { it.text.isNotBlank() }.take(8)
    }
    if (!enabled || validComments.isEmpty()) return
    val infiniteTransition = rememberInfiniteTransition(label = "danmaku")
    val phase by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 12000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "danmaku_scroll"
    )
    BoxWithConstraints(modifier = modifier) {
        val widthPx = with(LocalDensity.current) { maxWidth.toPx() }
        validComments.forEachIndexed { index, item ->
            val track = index % 3
            val stagger = (index * 0.19f) % 1f
            val localProgress = (phase + stagger) % 1f
            val xPx = widthPx * (1.05f - localProgress * 1.95f)
            val yDp = (track * 30).dp
            val textColor = if (item.colorHex == 0L) Color.White else Color(item.colorHex)
            Text(
                text = item.text.trim(),
                color = textColor,
                fontSize = if (item.isHighlight) 13.sp else 12.sp,
                fontWeight = if (item.isHighlight) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier
                    .offset { IntOffset(xPx.roundToInt(), 0) }
                    .padding(top = yDp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(
                        if (item.isHighlight) Color(0x991F1400) else Color(0x66000000)
                    )
                    .padding(horizontal = 10.dp, vertical = 3.dp)
            )
        }
    }
}
