package com.huangguo.drama.ui.workbench

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkCorner
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

/**
 * P2 Progressive Disclosure：极简工作室风格折叠卡片「高级后期与发行参数」
 * 统一收纳低频/专业参数：字幕烧录微调、转场节奏预设、水印角位、多画幅封面矩阵、
 * 16:9↔9:16 智能重构图、WorkManager 后台队列、多集批量归档与专业剪辑工程导出。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleAdvancedPostProductionDisclosureCard(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    currentEp: Episode,
    projectAspectRatio: String,
    episodes: List<Episode>,
    shots: List<StoryboardShot>,
    context: Context,
    scope: CoroutineScope,
    isMerging: Boolean,
    isMergingLongFilm: Boolean,
    isGeneratingCover: Boolean,
    subtitleBurnInConfig: SubtitleBurnInConfig,
    onSubtitleBurnInConfigChange: (SubtitleBurnInConfig) -> Unit,
    selectedTransitionPreset: TransitionDurationPreset,
    onTransitionPresetChange: (TransitionDurationPreset) -> Unit,
    episodeDefaultTransition: String,
    onEpisodeDefaultTransitionChange: (String) -> Unit,
    onUpdateEpisodeDefaultTransition: ((episodeId: String, transitionType: String) -> Unit)?,
    watermarkCorner: WatermarkCorner,
    onWatermarkCornerChange: (WatermarkCorner) -> Unit,
    watermarkOpacity: Float,
    onWatermarkOpacityChange: (Float) -> Unit,
    selectedCoverAspect: CoverAspectPreset,
    onCoverAspectChange: (CoverAspectPreset) -> Unit,
    onGenerateCoverPosterWithAspect: ((episodeId: String, preset: CoverAspectPreset) -> Unit)?,
    onGenerateCoverPoster: (episodeId: String) -> Unit,
    selectedReframeMode: ReframeMode,
    onReframeModeChange: (ReframeMode) -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit,
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)?,
    lastWave8ExportFile: File?,
    lastWave8ExportLabel: String,
    onExportFcpXmlPackageZip: () -> Unit,
    onEnqueueBackgroundAssemble: () -> Unit,
    selectedMergeIds: List<String>,
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit,
    showBatchArchiveDialog: Boolean,
    onOpenBatchArchiveDialog: () -> Unit,
    isExportingStoryboardPdf: Boolean,
    onExportStoryboardPdf: (episodeId: String) -> Unit,
    proExportStatus: ProExportStatusUi,
    selectedPublishPlatform: PublishPlatformPreset,
    onSelectPublishPlatform: ((PublishPlatformPreset) -> Unit)?,
    onExportFcpXml: (episodeId: String) -> Unit,
    onExportProjectFcpxml: (() -> Unit)?,
    onExportAssSubtitles: (episodeId: String) -> Unit,
    onGeneratePublishPack: (episodeId: String) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val oppositeAspect = remember(projectAspectRatio) {
        resolveOppositeReframeAspect(projectAspectRatio)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFFFFFF))
            .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggleExpanded() },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "高级后期与发行参数",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "字号 ${String.format(Locale.US, "%.2fx", subtitleBurnInConfig.fontScale)} · ${selectedTransitionPreset.label} · 水印${watermarkCorner.label} · 封面 ${selectedCoverAspect.ratio} · 重构图/队列/专业工程",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = if (expanded) "收起" else "展开",
                color = Color(0xFF2563EB),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2563EB).copy(alpha = 0.08f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }

        if (expanded) {
            // 1. 字幕烧录微调
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "字幕烧录微调",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "字号 0.85x" to 0.85f,
                            "字号 1.0x" to 1.0f,
                            "字号 1.15x" to 1.15f,
                            "字号 1.30x" to 1.30f
                        ).forEach { (label, scale) ->
                            ChipButton(
                                label = label,
                                selected = abs(subtitleBurnInConfig.fontScale - scale) < 0.02f
                            ) {
                                onSubtitleBurnInConfigChange(subtitleBurnInConfig.copy(fontScale = scale).normalized())
                            }
                        }
                        listOf(
                            "细描边 0.7x" to 0.7f,
                            "标准描边 1.0x" to 1.0f,
                            "粗描边 1.4x" to 1.4f
                        ).forEach { (label, stroke) ->
                            ChipButton(
                                label = label,
                                selected = abs(subtitleBurnInConfig.strokeWidthScale - stroke) < 0.05f
                            ) {
                                onSubtitleBurnInConfigChange(subtitleBurnInConfig.copy(strokeWidthScale = stroke).normalized())
                            }
                        }
                        listOf(
                            "位置偏上" to -0.10f,
                            "位置默认" to 0f,
                            "位置偏下" to 0.10f
                        ).forEach { (label, offset) ->
                            ChipButton(
                                label = label,
                                selected = abs(subtitleBurnInConfig.verticalOffsetNdc - offset) < 0.02f
                            ) {
                                onSubtitleBurnInConfigChange(subtitleBurnInConfig.copy(verticalOffsetNdc = offset).normalized())
                            }
                        }
                        ChipButton(
                            label = if (subtitleBurnInConfig.respectVerticalSafeArea) "竖屏安全区：开" else "竖屏安全区：关",
                            selected = subtitleBurnInConfig.respectVerticalSafeArea
                        ) {
                            onSubtitleBurnInConfigChange(
                                subtitleBurnInConfig.copy(
                                    respectVerticalSafeArea = !subtitleBurnInConfig.respectVerticalSafeArea
                                )
                            )
                        }
                        ChipButton(
                            label = if (subtitleBurnInConfig.showSpeakerBadge) "角色名角标：开" else "角色名角标：关",
                            selected = subtitleBurnInConfig.showSpeakerBadge
                        ) {
                            onSubtitleBurnInConfigChange(
                                subtitleBurnInConfig.copy(
                                    showSpeakerBadge = !subtitleBurnInConfig.showSpeakerBadge
                                )
                            )
                        }
                    }
                }

                // 2. 转场时长预设与全集默认转场
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "转场时长预设与全集默认转场",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        TransitionDurationPreset.entries.forEach { preset ->
                            ChipButton(
                                label = preset.label,
                                selected = selectedTransitionPreset == preset
                            ) {
                                onTransitionPresetChange(preset)
                                onStatusMessage("转场节奏预设已切换：${preset.label}")
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "硬切" to "cut",
                            "闪白" to "flash_white",
                            "黑场淡入" to "fade_black",
                            "左推" to "slide_left",
                            "擦除" to "wipe_left"
                        ).forEach { (label, transId) ->
                            ChipButton(
                                label = "默认：$label",
                                selected = episodeDefaultTransition == transId
                            ) {
                                onEpisodeDefaultTransitionChange(transId)
                                if (onUpdateEpisodeDefaultTransition != null) {
                                    onUpdateEpisodeDefaultTransition(currentEp.id, transId)
                                } else {
                                    onStatusMessage("本集默认转场已设为：$label")
                                }
                            }
                        }
                    }
                }

                // 3. 水印角位
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "水印角位",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        WatermarkCorner.entries.forEach { corner ->
                            ChipButton(
                                label = corner.label,
                                selected = watermarkCorner == corner
                            ) {
                                onWatermarkCornerChange(corner)
                                onStatusMessage("水印角位已切换：${corner.label}")
                            }
                        }
                    }
                    Text(
                        text = String.format(Locale.US, "水印不透明度 %.0f%%", watermarkOpacity * 100f),
                        color = HuangguoColors.TextSecondary, fontSize = 11.sp
                    )
                    Slider(value = watermarkOpacity, onValueChange = onWatermarkOpacityChange,
                        valueRange = 0.1f..1f, steps = 17)
                }

                // 4. 多画幅封面海报矩阵
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "封面海报画幅",
                        color = HuangguoColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CoverAspectPreset.entries.forEach { preset ->
                            ChipButton(
                                label = preset.ratio,
                                selected = selectedCoverAspect == preset
                            ) {
                                onCoverAspectChange(preset)
                                onStatusMessage("封面海报画幅已选：${preset.ratio}（${preset.width}x${preset.height}）")
                            }
                        }
                        ChipButton(
                            label = if (isGeneratingCover) "生成海报中..." else "生成 ${selectedCoverAspect.ratio} 封面",
                            selected = true,
                            enabled = !isGeneratingCover
                        ) {
                            if (onGenerateCoverPosterWithAspect != null) {
                                onGenerateCoverPosterWithAspect(currentEp.id, selectedCoverAspect)
                            } else {
                                onGenerateCoverPoster(currentEp.id)
                            }
                        }
                    }
                }
            }

            // 5. 高级导出与后台成片（Wave-8：智能重构图 + FCPXML ZIP + 后台队列 + 多集批量归档）
            AssembleWave8AdvancedExportSection(
                projectAspectRatio = projectAspectRatio,
                oppositeAspect = oppositeAspect,
                episodes = episodes,
                shots = shots,
                context = context,
                scope = scope,
                isExportBusy = isMerging || isMergingLongFilm,
                selectedReframeMode = selectedReframeMode,
                onReframeModeChange = onReframeModeChange,
                onReframeEpisodeVideo = onReframeEpisodeVideo,
                onReframeEpisodeVideoWithMode = onReframeEpisodeVideoWithMode,
                lastWave8ExportFile = lastWave8ExportFile,
                lastWave8ExportLabel = lastWave8ExportLabel,
                onExportFcpXmlPackageZip = onExportFcpXmlPackageZip,
                onEnqueueBackgroundAssemble = onEnqueueBackgroundAssemble,
                selectedMergeIds = selectedMergeIds,
                onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
                showBatchArchiveDialog = showBatchArchiveDialog,
                onOpenBatchArchiveDialog = onOpenBatchArchiveDialog,
                onStatusMessage = onStatusMessage
            )

            // 6. 专业剪辑与导演分镜导出（Wave-3）
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = if (isExportingStoryboardPdf) "导出导演分镜 PDF 中..." else "导出导演分镜 PDF",
                        selected = false,
                        enabled = !isExportingStoryboardPdf
                    ) {
                        onExportStoryboardPdf(currentEp.id)
                    }
                }

                ProExportAndPublishPanel(
                    status = proExportStatus,
                    canExport = !isMerging,
                    initiallyExpanded = false,
                    onExportFcpxml = { onExportFcpXml(currentEp.id) },
                    onExportAssSubtitle = { onExportAssSubtitles(currentEp.id) },
                    onGeneratePublishPack = { onGeneratePublishPack(currentEp.id) },
                    selectedPlatform = selectedPublishPlatform,
                    onSelectPlatform = onSelectPublishPlatform,
                    onExportProjectFcpxml = onExportProjectFcpxml
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleWave8AdvancedExportSection(
    projectAspectRatio: String,
    oppositeAspect: String,
    episodes: List<Episode>,
    shots: List<StoryboardShot>,
    context: Context,
    scope: CoroutineScope,
    isExportBusy: Boolean,
    selectedReframeMode: ReframeMode,
    onReframeModeChange: (ReframeMode) -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit,
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)?,
    lastWave8ExportFile: File?,
    lastWave8ExportLabel: String,
    onExportFcpXmlPackageZip: () -> Unit,
    onEnqueueBackgroundAssemble: () -> Unit,
    selectedMergeIds: List<String>,
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit,
    showBatchArchiveDialog: Boolean,
    onOpenBatchArchiveDialog: () -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val isPortraitTargetRecommended = oppositeAspect == VideoAspectRatio.PORTRAIT_9_16.ratio

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "高级导出与后台成片",
                color = HuangguoColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "当前画幅 $projectAspectRatio → 推荐 $oppositeAspect",
                color = Color(0xFF2563EB),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        // 16:9 <-> 9:16 智能重构图导出
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "16:9 ↔ 9:16 智能重构图导出（免重绘跨画幅适配，自动虚化填充或居中裁剪）",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    ReframeMode.CENTER_CROP to "居中裁剪",
                    ReframeMode.BLUR_PILLARBOX to "模糊背景",
                    ReframeMode.OFFSET_CROP to "偏移裁剪"
                ).forEach { (mode, label) ->
                    ChipButton(
                        label = label,
                        selected = selectedReframeMode == mode,
                        enabled = !isExportBusy
                    ) {
                        onReframeModeChange(mode)
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = if (isPortraitTargetRecommended) {
                        "推荐：转 9:16 竖屏成片"
                    } else {
                        "导出 9:16 竖屏成片"
                    },
                    selected = isPortraitTargetRecommended,
                    enabled = !isExportBusy
                ) {
                    onStatusMessage("正在启动 9:16 竖屏智能重构图导出...")
                    if (onReframeEpisodeVideoWithMode != null) {
                        onReframeEpisodeVideoWithMode(VideoAspectRatio.PORTRAIT_9_16.ratio, selectedReframeMode)
                    } else {
                        onReframeEpisodeVideo(VideoAspectRatio.PORTRAIT_9_16.ratio)
                    }
                }
                ChipButton(
                    label = if (!isPortraitTargetRecommended) {
                        "推荐：转 16:9 横屏成片"
                    } else {
                        "导出 16:9 横屏成片"
                    },
                    selected = !isPortraitTargetRecommended,
                    enabled = !isExportBusy
                ) {
                    onStatusMessage("正在启动 16:9 横屏智能重构图导出...")
                    if (onReframeEpisodeVideoWithMode != null) {
                        onReframeEpisodeVideoWithMode(VideoAspectRatio.LANDSCAPE_16_9.ratio, selectedReframeMode)
                    } else {
                        onReframeEpisodeVideo(VideoAspectRatio.LANDSCAPE_16_9.ratio)
                    }
                }
            }
        }

        // FCPXML + 素材自包含 ZIP 包
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "字幕与剪辑工程包含全部分镜。未成片时导出草稿，缺少视频的镜头按估算时长占位。",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = "导出 FCPXML + 素材自包含 ZIP",
                    selected = false,
                    enabled = shots.isNotEmpty() && !isExportBusy
                ) {
                    onStatusMessage("正在打包 FCPXML + 素材自包含 ZIP...")
                    onExportFcpXmlPackageZip()
                }
            }
        }

        // 后台队列与多集批量成片归档
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "WorkManager 后台渲染队列（切后台或锁屏不中断）与多集批量归档",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ChipButton(
                    label = "后台单集成片入队",
                    selected = false,
                    enabled = shots.isNotEmpty()
                ) {
                    onEnqueueBackgroundAssemble()
                }
                ChipButton(
                    label = "后台长片合集入队",
                    selected = false,
                    enabled = selectedMergeIds.isNotEmpty() && !isExportBusy
                ) {
                    onEnqueueBackgroundMergeLongFilm(selectedMergeIds)
                }
                ChipButton(
                    label = "多集批量成片与归档导出 (${episodes.size}集)",
                    selected = showBatchArchiveDialog,
                    enabled = episodes.isNotEmpty() && !isExportBusy
                ) {
                    onOpenBatchArchiveDialog()
                }
            }
        }

        var recentWave8FileState by remember(lastWave8ExportFile?.absolutePath) { mutableStateOf<File?>(null) }
        LaunchedEffect(lastWave8ExportFile?.absolutePath) {
            val candidate = lastWave8ExportFile
            recentWave8FileState = if (candidate == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    candidate.takeIf { it.exists() && it.isFile }
                }
            }
        }
        val recentWave8File = recentWave8FileState
        if (recentWave8File != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFFFFFFFF))
                    .border(1.dp, Color(0xFFE2E8F0), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "最近导出交付：${lastWave8ExportLabel.ifBlank { "Wave-8 导出文件" }} · ${recentWave8File.name}",
                    color = HuangguoColors.TextPrimary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "系统分享",
                        selected = true
                    ) {
                        ExportDeliveryHelper.shareFile(
                            context = context,
                            file = recentWave8File,
                            chooserTitle = "分享 ${recentWave8File.name}"
                        ).onFailure { err ->
                            onStatusMessage("系统分享失败：${err.message ?: "未知错误"}")
                        }
                    }
                    ChipButton(
                        label = "保存到下载",
                        selected = false
                    ) {
                        scope.launch {
                            val savedResult = withContext(Dispatchers.IO) {
                                ExportDeliveryHelper.saveFileToPublicDownloads(context, recentWave8File)
                            }
                            savedResult.fold(
                                onSuccess = { onStatusMessage(if (it.startsWith("content://")) "已保存到系统下载目录：${recentWave8File.name}" else "已保存到应用目录：$it") },
                                onFailure = { err -> onStatusMessage("保存到下载失败：${err.message ?: "未知错误"}") }
                            )
                        }
                    }
                }
            }
        }
    }
}
