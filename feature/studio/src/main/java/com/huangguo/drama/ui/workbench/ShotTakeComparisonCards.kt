package com.huangguo.drama.ui.workbench

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File
import java.util.Locale

@Composable
internal fun TakeCandidateCompareCard(
    slotBadge: String,
    accentColor: Color,
    candidate: TakeCandidateInfo,
    onSelectFinalTake: (takeId: String) -> Unit,
    onPreviewTake: ((ShotTake) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val localVideoPath = remember(candidate.videoPath) {
        val trimmed = candidate.videoPath.trim()
        if (trimmed.isNotEmpty() && !trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            trimmed
        } else {
            ""
        }
    }
    val initialFileStatus = remember(candidate.videoPath) {
        val trimmed = candidate.videoPath.trim()
        when {
            trimmed.isEmpty() -> "路径为空"
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> "云端视频"
            else -> "检查中…"
        }
    }
    var fileStatus by remember(candidate.videoPath) { mutableStateOf(initialFileStatus) }
    LaunchedEffect(candidate.videoPath) {
        fileStatus = resolveTakeFileStatusOnIo(candidate.videoPath)
    }
    val fileName = remember(candidate.videoPath) {
        val trimmed = candidate.videoPath.trim()
        if (trimmed.isEmpty()) "无视频文件" else File(trimmed).name.ifBlank { trimmed }
    }
    var firstFrameBitmap by remember(localVideoPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(localVideoPath) {
        firstFrameBitmap = extractTakeFirstFrameBitmap(localVideoPath)
    }

    Surface(
        modifier = modifier.testTag("take_card_$slotBadge"),
        shape = RoundedCornerShape(14.dp),
        color = HuangguoColors.SurfaceCard,
        border = BorderStroke(
            width = if (candidate.isCurrentFinal) 1.5.dp else 1.dp,
            color = if (candidate.isCurrentFinal) HuangguoColors.EmeraldDone else HuangguoColors.BorderSubtle
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top badges
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = accentColor.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "画面 $slotBadge",
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                        color = accentColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (candidate.isCurrentFinal) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = HuangguoColors.SuccessSoftBg
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = HuangguoColors.EmeraldDone,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "当前定稿",
                                color = HuangguoColors.EmeraldDone,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Thumbnail / Video Path Preview Box
            val previewClickModifier = if (onPreviewTake != null) {
                Modifier.clickable { onPreviewTake(candidate.toShotTake()) }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .then(previewClickModifier)
                    .testTag("take_preview_${candidate.takeId}")
            ) {
                val frameBitmap = firstFrameBitmap
                if (frameBitmap != null) {
                    Image(
                        bitmap = frameBitmap.asImageBitmap(),
                        contentDescription = "Take 首帧预览",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag("take_preview_image_${candidate.takeId}")
                    )
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp),
                        shape = RoundedCornerShape(5.dp),
                        color = Color.Black.copy(alpha = 0.62f)
                    ) {
                        Text(
                            text = fileStatus,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.52f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "播放预览",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(Color.Black.copy(alpha = 0.58f))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = fileName,
                            fontSize = 9.5.sp,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (onPreviewTake != null) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "点击播放",
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = if (onPreviewTake != null) "播放预览" else null,
                            tint = accentColor,
                            modifier = Modifier.size(26.dp)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = fileStatus,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = HuangguoColors.TextPrimary
                        )
                        Text(
                            text = fileName,
                            fontSize = 10.sp,
                            color = HuangguoColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (onPreviewTake != null) {
                        Surface(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp),
                            shape = RoundedCornerShape(5.dp),
                            color = accentColor.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "点击播放",
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                        }
                    }
                }
            }

            // Metadata rows
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                TakeMetricRow(label = "模型", value = candidate.providerName.ifBlank { "未知" })
                TakeMetricRow(label = "Seed", value = candidate.seed?.toString() ?: "随机")
                TakeMetricRow(label = "耗时", value = "${candidate.durationSec}s")
                TakeMetricRow(
                    label = "花费",
                    value = String.format(Locale.US, "¥%.2f", candidate.costCny)
                )
                val qaScore = candidate.qaScore
                TakeMetricRow(
                    label = "质检评分",
                    value = qaScore?.let { "$it 分" } ?: "未质检",
                    valueColor = when {
                        qaScore == null -> HuangguoColors.TextMuted
                        qaScore >= 80 -> HuangguoColors.EmeraldDone
                        qaScore >= 60 -> HuangguoColors.WarningInk
                        else -> HuangguoColors.CrimsonHot
                    }
                )
                TakeMetricRow(
                    label = "文件大小",
                    value = TakeStorageCleaner.formatFileSize(candidate.fileSizeBytes)
                )
            }

            // Set as Final Button
            Button(
                onClick = { onSelectFinalTake(candidate.takeId) },
                enabled = !candidate.isCurrentFinal,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = HuangguoColors.MangoGold,
                    contentColor = Color.White,
                    disabledContainerColor = HuangguoColors.SurfaceElevated,
                    disabledContentColor = HuangguoColors.TextMuted
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("set_final_${candidate.takeId}")
            ) {
                Text(
                    text = if (candidate.isCurrentFinal) "已是定稿" else "设为定稿",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun TakeMetricRow(
    label: String,
    value: String,
    valueColor: Color = HuangguoColors.TextPrimary
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = HuangguoColors.TextMuted
        )
        Text(
            text = value,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
