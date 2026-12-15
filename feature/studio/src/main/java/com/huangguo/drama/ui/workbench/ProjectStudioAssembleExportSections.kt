package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.ui.components.HuangguoIcons
import com.huangguo.drama.ui.components.MangoGradientButton
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleDeliverySummaryCard(
    currentEp: Episode,
    readyClips: List<PreviewClip>,
    shots: List<StoryboardShot>,
    audioReadyCount: Int,
    selectedQualityPreset: ExportQualityPreset,
    finishingState: AssembleFinishingUiState,
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(currentEp.title, color = HuangguoColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "成片导出与工程交付",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )
        }
        Text(
            text = "已就绪分镜：${readyClips.size} / ${shots.size} 镜 · 已配音：$audioReadyCount 镜（多轨音画+字幕混剪）",
            color = HuangguoColors.TextSecondary,
            fontSize = 12.sp
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "画质档位",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
            ExportQualityPreset.entries.forEach { preset ->
                ChipButton(
                    label = preset.label,
                    selected = selectedQualityPreset == preset
                ) {
                    onFinishingStateChange(finishingState.copy(selectedQualityPreset = preset))
                    onStatusMessage("导出画质已切换：${preset.label}")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleMainActionsCard(
    currentEp: Episode,
    readyClips: List<PreviewClip>,
    isMerging: Boolean,
    mergeProgress: Int,
    hasActiveExportJob: Boolean,
    onCancelExport: () -> Unit,
    reuseCachedIfUnchanged: Boolean,
    finishingState: AssembleFinishingUiState,
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit,
    onStatusMessage: (String) -> Unit,
    bgmBusy: Boolean,
    assemblyRequestPending: Boolean,
    onRequestExport: () -> Unit,
    onPreviewSequence: (StudioPreview) -> Unit,
    selectedBgmFile: File?,
    bgmVolume: Float,
    exportArtifacts: AssembleExportArtifactsSnapshot,
    isPublishing: Boolean,
    onPublish: (String) -> Unit,
    onOpenTheater: () -> Unit,
    qaReport: EpisodeQaReport?,
    lastProjectBackup: ProjectBackupSummary?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isMerging || mergeProgress in 1..99) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LinearProgressIndicator(
                    progress = { (mergeProgress / 100f).coerceIn(0f, 1f) },
                    color = HuangguoColors.MangoGold,
                    trackColor = HuangguoColors.SurfaceElevated,
                    modifier = Modifier.weight(1f)
                )
                if (hasActiveExportJob) {
                    ChipButton(
                        label = "取消导出",
                        selected = false,
                        enabled = true
                    ) {
                        onCancelExport()
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.InsetSurface)
                .border(
                    1.dp,
                    if (reuseCachedIfUnchanged) HuangguoColors.MangoGold.copy(alpha = 0.4f) else HuangguoColors.BorderSubtle,
                    RoundedCornerShape(12.dp)
                )
                .clickable {
                    val next = !reuseCachedIfUnchanged
                    onFinishingStateChange(finishingState.copy(reuseCachedIfUnchanged = next))
                    onStatusMessage(
                        if (next) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                    )
                }
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "复用未变更渲染缓存",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "输入未变时秒级复用上次成片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            ChipButton(
                label = if (reuseCachedIfUnchanged) "已开启" else "已关闭",
                selected = reuseCachedIfUnchanged
            ) {
                val next = !reuseCachedIfUnchanged
                onFinishingStateChange(finishingState.copy(reuseCachedIfUnchanged = next))
                onStatusMessage(
                    if (next) "已开启未变更渲染缓存复用" else "已关闭渲染缓存复用，本次将强制重渲"
                )
            }
        }

        MangoGradientButton(
            text = if (isMerging) "合成导出中..." else "合成导出 MP4",
            enabled = readyClips.isNotEmpty() && !isMerging && !bgmBusy && !assemblyRequestPending,
            onClick = { onRequestExport() },
            icon = {
                Icon(HuangguoIcons.MovieCreation, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            },
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(HuangguoColors.SurfaceElevated)
                .clickable(enabled = readyClips.isNotEmpty()) {
                    onPreviewSequence(
                        StudioPreview(readyClips, selectedBgmFile?.absolutePath.orEmpty(), bgmVolume)
                    )
                }
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(HuangguoIcons.VideoLibrary, contentDescription = null, tint = HuangguoColors.MangoGold, modifier = Modifier.size(17.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("时间轴连播预演", color = HuangguoColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        if (exportArtifacts.hasExportedMp4 && currentEp.exportedVideoPath.isNotBlank()) {
            Text(
                text = "已导出成片：${File(currentEp.exportedVideoPath).name}",
                color = HuangguoColors.EmeraldDone,
                fontSize = 12.sp
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChipButton(
                label = if (isPublishing) "发布中…" else "发布到本机剧场",
                selected = false,
                enabled = !isPublishing && !isMerging && exportArtifacts.hasExportedMp4
            ) { onPublish(currentEp.id) }
            ChipButton(label = "打开影视剧场", selected = false) { onOpenTheater() }
        }
        if (qaReport != null) {
            AssembleQaReportCard(qaReport = qaReport)
        }

        if (lastProjectBackup != null) {
            Text(
                text = "最近工程备份：${lastProjectBackup.filePath}（${lastProjectBackup.episodeCount}集 · ${lastProjectBackup.shotCount}镜）",
                color = HuangguoColors.EmeraldDone,
                fontSize = 11.sp
            )
        }
    }
}
