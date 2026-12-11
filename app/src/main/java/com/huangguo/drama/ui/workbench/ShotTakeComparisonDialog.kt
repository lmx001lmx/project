package com.huangguo.drama.ui.workbench

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeStorageCleaner
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * 多版本候选画面 A/B 同屏对比与废弃 Take 清理弹窗。
 * 使用 Material 3 Dialog + Surface + Column + LazyColumn，避免 AlertDialog 嵌套 verticalScroll 的布局问题。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShotTakeComparisonDialog(
    shotTitle: String,
    candidates: List<TakeCandidateInfo>,
    onDismiss: () -> Unit,
    onSelectFinalTake: (takeId: String) -> Unit,
    onCleanupObsoleteTakes: (keepTakeId: String) -> Unit,
    modifier: Modifier = Modifier,
    onPreviewTake: ((ShotTake) -> Unit)? = null
) {
    val defaultAId = remember(candidates) {
        candidates.firstOrNull { it.isCurrentFinal }?.takeId ?: candidates.firstOrNull()?.takeId
    }
    val defaultBId = remember(candidates, defaultAId) {
        candidates.firstOrNull { it.takeId != defaultAId }?.takeId ?: defaultAId
    }

    var selectedAId by remember(candidates) { mutableStateOf(defaultAId) }
    var selectedBId by remember(candidates) { mutableStateOf(defaultBId) }
    var sideBySide by remember { mutableStateOf(true) }

    val candidateA = candidates.firstOrNull { it.takeId == selectedAId } ?: candidates.firstOrNull()
    val candidateB = candidates.firstOrNull { it.takeId == selectedBId }
        ?: candidates.firstOrNull { it.takeId != candidateA?.takeId }

    val keepTakeId = candidates.firstOrNull { it.isCurrentFinal }?.takeId
        ?: candidateA?.takeId
        ?: ""
    val obsoleteCount = if (keepTakeId.isNotEmpty()) {
        candidates.count { it.takeId != keepTakeId }
    } else {
        0
    }
    val reclaimableBytes = remember(candidates, keepTakeId) {
        if (keepTakeId.isEmpty()) 0L else TakeStorageCleaner.estimateReclaimableBytes(candidates, keepTakeId)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 760.dp)
                .testTag("shot_take_comparison_dialog"),
            shape = RoundedCornerShape(18.dp),
            color = HuangguoColors.ObsidianBg,
            border = BorderStroke(1.dp, HuangguoColors.BorderSubtle),
            shadowElevation = 6.dp
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(HuangguoColors.SurfaceCard)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "候选画面 A/B 对比",
                            style = MaterialTheme.typography.titleMedium,
                            color = HuangguoColors.TextPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "$shotTitle · 共 ${candidates.size} 个版本",
                            style = MaterialTheme.typography.labelMedium,
                            color = HuangguoColors.TextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { sideBySide = !sideBySide }
                            .testTag("take_layout_toggle"),
                        shape = RoundedCornerShape(10.dp),
                        color = HuangguoColors.AccentSoftBg,
                        border = BorderStroke(1.dp, HuangguoColors.MangoGold.copy(alpha = 0.25f))
                    ) {
                        Text(
                            text = if (sideBySide) "左右同屏" else "上下同屏",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            color = HuangguoColors.MangoGold,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    Spacer(modifier = Modifier.width(6.dp))

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(34.dp)
                            .testTag("take_dialog_close")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭对比弹窗",
                            tint = HuangguoColors.TextSecondary
                        )
                    }
                }

                // Body
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (candidates.isEmpty()) {
                        item(key = "empty_state") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = HuangguoColors.SurfaceCard,
                                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = "暂无可对比的候选 Take",
                                        color = HuangguoColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = "生成分镜视频后，可在多版本间进行 A/B 同屏对比与存储清理。",
                                        color = HuangguoColors.TextMuted,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    } else {
                        // A / B Selector Strips
                        item(key = "slot_selectors") {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                color = HuangguoColors.SurfaceCard,
                                border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TakeSlotSelectorRow(
                                        slotLabel = "A 槽位",
                                        accentColor = HuangguoColors.MangoGold,
                                        candidates = candidates,
                                        selectedTakeId = candidateA?.takeId,
                                        tagPrefix = "select_a_",
                                        onSelect = { selectedAId = it }
                                    )
                                    if (candidates.size >= 2) {
                                        TakeSlotSelectorRow(
                                            slotLabel = "B 槽位",
                                            accentColor = HuangguoColors.MangoAmber,
                                            candidates = candidates,
                                            selectedTakeId = candidateB?.takeId,
                                            tagPrefix = "select_b_",
                                            onSelect = { selectedBId = it }
                                        )
                                    }
                                }
                            }
                        }

                        // Comparison Cards
                        item(key = "comparison_cards") {
                            if (sideBySide && candidateA != null && candidateB != null && candidateA.takeId != candidateB.takeId) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("comparison_side_by_side"),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    TakeCandidateCompareCard(
                                        slotBadge = "A",
                                        accentColor = HuangguoColors.MangoGold,
                                        candidate = candidateA,
                                        onSelectFinalTake = onSelectFinalTake,
                                        onPreviewTake = onPreviewTake,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TakeCandidateCompareCard(
                                        slotBadge = "B",
                                        accentColor = HuangguoColors.MangoAmber,
                                        candidate = candidateB,
                                        onSelectFinalTake = onSelectFinalTake,
                                        onPreviewTake = onPreviewTake,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("comparison_stacked"),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (candidateA != null) {
                                        TakeCandidateCompareCard(
                                            slotBadge = "A",
                                            accentColor = HuangguoColors.MangoGold,
                                            candidate = candidateA,
                                            onSelectFinalTake = onSelectFinalTake,
                                            onPreviewTake = onPreviewTake,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    if (candidateB != null && candidateB.takeId != candidateA?.takeId) {
                                        TakeCandidateCompareCard(
                                            slotBadge = "B",
                                            accentColor = HuangguoColors.MangoAmber,
                                            candidate = candidateB,
                                            onSelectFinalTake = onSelectFinalTake,
                                            onPreviewTake = onPreviewTake,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Footer: Obsolete Take Cleanup
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HuangguoColors.SurfaceCard,
                    border = BorderStroke(1.dp, HuangguoColors.BorderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        OutlinedButton(
                            onClick = {
                                if (keepTakeId.isNotEmpty() && obsoleteCount > 0) {
                                    onCleanupObsoleteTakes(keepTakeId)
                                }
                            },
                            enabled = keepTakeId.isNotEmpty() && obsoleteCount > 0,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                1.dp,
                                if (obsoleteCount > 0) HuangguoColors.CrimsonHot.copy(alpha = 0.45f)
                                else HuangguoColors.BorderSubtle
                            ),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (obsoleteCount > 0) HuangguoColors.ErrorSoftBg else HuangguoColors.InsetSurface,
                                contentColor = if (obsoleteCount > 0) HuangguoColors.ErrorInk else HuangguoColors.TextMuted
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("cleanup_obsolete_takes_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "清理其余废弃 Take（释放 ${TakeStorageCleaner.formatMegabytes(reclaimableBytes)}）",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TakeSlotSelectorRow(
    slotLabel: String,
    accentColor: Color,
    candidates: List<TakeCandidateInfo>,
    selectedTakeId: String?,
    tagPrefix: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = slotLabel,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = HuangguoColors.TextSecondary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            candidates.forEachIndexed { index, candidate ->
                val isSelected = candidate.takeId == selectedTakeId
                Surface(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onSelect(candidate.takeId) }
                        .testTag("$tagPrefix${candidate.takeId}"),
                    shape = RoundedCornerShape(8.dp),
                    color = if (isSelected) accentColor else HuangguoColors.InsetSurface,
                    border = BorderStroke(
                        1.dp,
                        if (isSelected) accentColor else HuangguoColors.BorderSubtle
                    )
                ) {
                    Text(
                        text = buildString {
                            append("Take #${index + 1}")
                            if (candidate.isCurrentFinal) append(" · 定稿")
                        },
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                        fontSize = 11.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isSelected) Color.White else HuangguoColors.TextPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun TakeCandidateCompareCard(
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
                TakeMetricRow(
                    label = "质检评分",
                    value = candidate.qaScore?.let { "$it 分" } ?: "未质检",
                    valueColor = when {
                        candidate.qaScore == null -> HuangguoColors.TextMuted
                        candidate.qaScore >= 80 -> HuangguoColors.EmeraldDone
                        candidate.qaScore >= 60 -> HuangguoColors.WarningInk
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

private const val TAKE_PREVIEW_MAX_DIMENSION = 480

internal suspend fun resolveTakeFileStatusOnIo(videoPath: String): String {
    val trimmed = videoPath.trim()
    return when {
        trimmed.isEmpty() -> "路径为空"
        trimmed.startsWith("http://") || trimmed.startsWith("https://") -> "云端视频"
        else -> withContext(Dispatchers.IO) {
            val file = File(trimmed)
            if (file.exists() && file.isFile) "本地就绪" else "本地文件缺失"
        }
    }
}

internal fun computeDownscaledDimensions(
    width: Int,
    height: Int,
    maxDimension: Int = TAKE_PREVIEW_MAX_DIMENSION
): Pair<Int, Int> {
    if (width <= 0 || height <= 0 || maxDimension <= 0) return width to height
    val maxSide = maxOf(width, height)
    if (maxSide <= maxDimension) return width to height
    val scale = maxDimension.toFloat() / maxSide.toFloat()
    val targetW = (width * scale).toInt().coerceAtLeast(1)
    val targetH = (height * scale).toInt().coerceAtLeast(1)
    return targetW to targetH
}

private suspend fun extractTakeFirstFrameBitmap(localVideoPath: String): Bitmap? {
    val trimmed = localVideoPath.trim()
    if (trimmed.isEmpty() || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
        return null
    }
    return withContext(Dispatchers.IO) {
        val file = File(trimmed)
        if (!file.exists() || !file.isFile || file.length() <= 0L) {
            return@withContext null
        }
        runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        TAKE_PREVIEW_MAX_DIMENSION,
                        TAKE_PREVIEW_MAX_DIMENSION
                    ) ?: retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        TAKE_PREVIEW_MAX_DIMENSION,
                        TAKE_PREVIEW_MAX_DIMENSION
                    )
                } else {
                    val raw = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L)
                    if (raw != null) {
                        val (targetW, targetH) = computeDownscaledDimensions(
                            width = raw.width,
                            height = raw.height,
                            maxDimension = TAKE_PREVIEW_MAX_DIMENSION
                        )
                        if (targetW < raw.width || targetH < raw.height) {
                            val scaled = Bitmap.createScaledBitmap(raw, targetW, targetH, true)
                            if (scaled !== raw) {
                                raw.recycle()
                            }
                            scaled
                        } else {
                            raw
                        }
                    } else {
                        null
                    }
                }
            } finally {
                runCatching { retriever.release() }
            }
        }.getOrNull()
    }
}

private fun TakeCandidateInfo.toShotTake(): ShotTake {
    val trimmed = videoPath.trim()
    val isRemote = trimmed.startsWith("http://") || trimmed.startsWith("https://")
    return ShotTake(
        id = takeId,
        shotId = "",
        projectId = "",
        providerId = providerName,
        modelName = providerName,
        remoteVideoUrl = if (isRemote) trimmed else "",
        localVideoPath = if (isRemote) "" else trimmed,
        isSelected = isCurrentFinal,
        createdAt = createdAtMs
    )
}
