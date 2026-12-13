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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportDeliveryHelper
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.QaVerdict
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkCorner
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleLongFilmAndCacheCard(
    projectTitle: String,
    episodes: List<Episode>,
    exportedEpisodes: List<Episode>,
    selectedMergeIds: List<String>,
    onMergeSelectionChange: (Set<String>) -> Unit,
    isMerging: Boolean,
    isMergingLongFilm: Boolean,
    isBuildingChapterTimestamps: Boolean,
    isCleaningCache: Boolean,
    hasActiveExportJob: Boolean,
    lastLongFilmOutput: Pair<File, File>?,
    lastLongFilmPath: String?,
    isExportingLongFilmToGallery: Boolean,
    onMergeChaptersToLongFilm: (List<String>) -> Unit,
    onBuildLongFilmChapters: (List<String>) -> Unit,
    onCleanupProjectCache: () -> Unit,
    onCancelExport: () -> Unit,
    onExportLongFilmToGallery: (videoPath: String, displayTitle: String) -> Unit,
    onEnqueueBackgroundMergeLongFilm: ((List<String>) -> Unit)? = null
) {
    val exportedEpisodeIds = exportedEpisodes.map { it.id }
    val selectedMergeIdSet = selectedMergeIds.toSet()
    val allExportedSelected = exportedEpisodes.isNotEmpty() && selectedMergeIds.size == exportedEpisodes.size

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(HuangguoColors.SurfaceCard)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(16.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "多章合片与缓存管理",
                color = HuangguoColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "已成片 ${exportedEpisodes.size}/${episodes.size} 章",
                color = HuangguoColors.MangoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        if (exportedEpisodes.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item(key = "select_all_merge") {
                    ChipButton(
                        label = "全选",
                        selected = allExportedSelected,
                        enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                    ) {
                        onMergeSelectionChange(if (allExportedSelected) {
                            emptySet()
                        } else {
                            exportedEpisodeIds.toSet()
                        })
                    }
                }
                items(exportedEpisodes, key = { it.id }) { ep ->
                    val isChecked = ep.id in selectedMergeIdSet
                    ChipButton(
                        label = if (isChecked) "✓ 第${ep.episodeNumber}章" else "第${ep.episodeNumber}章",
                        selected = isChecked,
                        enabled = !isMergingLongFilm && !isBuildingChapterTimestamps
                    ) {
                        onMergeSelectionChange(if (isChecked) {
                            selectedMergeIdSet - ep.id
                        } else {
                            selectedMergeIdSet + ep.id
                        })
                    }
                }
            }
        }
        val recommendBackgroundMerge = selectedMergeIds.size >= 5
        if (recommendBackgroundMerge && onEnqueueBackgroundMergeLongFilm != null) {
            Text(
                text = "已选 ${selectedMergeIds.size} 章，推荐使用「后台队列合片长视频」防止长时合成中断",
                color = HuangguoColors.WarningInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (onEnqueueBackgroundMergeLongFilm != null) {
                ChipButton(
                    label = if (recommendBackgroundMerge) {
                        "后台队列合片（推荐，${selectedMergeIds.size}章）"
                    } else {
                        "后台队列合片长视频"
                    },
                    selected = recommendBackgroundMerge && !isMergingLongFilm,
                    enabled = selectedMergeIds.isNotEmpty() && !isMergingLongFilm && !isMerging
                ) {
                    onEnqueueBackgroundMergeLongFilm(selectedMergeIds)
                }
            }
            ChipButton(
                label = if (isMergingLongFilm) "多章合片导出中..." else "多章合片导出长视频",
                selected = !recommendBackgroundMerge && selectedMergeIds.isNotEmpty() && !isMergingLongFilm,
                enabled = selectedMergeIds.isNotEmpty() && !isMergingLongFilm && !isMerging
            ) {
                onMergeChaptersToLongFilm(selectedMergeIds)
            }
            ChipButton(
                label = if (isBuildingChapterTimestamps) "生成时间码中..." else "复制章节时间码目录",
                selected = false,
                enabled = selectedMergeIds.isNotEmpty() && !isBuildingChapterTimestamps && !isMergingLongFilm
            ) {
                onBuildLongFilmChapters(selectedMergeIds)
            }
            ChipButton(
                label = if (isCleaningCache) "清理缓存中..." else "清理已成片临时缓存",
                selected = false,
                enabled = !isCleaningCache && !isMerging && !isMergingLongFilm
            ) {
                onCleanupProjectCache()
            }
        }
        if (isMergingLongFilm) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LinearProgressIndicator(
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
        if (lastLongFilmOutput != null) {
            Text(
                text = "已合片导出：${lastLongFilmOutput.first.name} + ${lastLongFilmOutput.second.name}",
                color = HuangguoColors.EmeraldDone,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!lastLongFilmPath.isNullOrBlank()) {
            ChipButton(
                label = when {
                    isExportingLongFilmToGallery -> "保存长片中..."
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q -> "保存长片到系统相册"
                    else -> "保存长片到应用影片目录"
                },
                selected = true,
                enabled = !isExportingLongFilmToGallery
            ) {
                val title = projectTitle.ifBlank { "长片合集" }
                onExportLongFilmToGallery(lastLongFilmPath, title)
            }
        }
    }
}

@Composable
internal fun AssembleAudioVideoSyncDiagnosticsCard(
    episodeId: String,
    syncIssues: List<AudioVideoSyncIssue>,
    isCalibratingDurations: Boolean,
    onCalibrateShotDurations: (episodeId: String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.InsetSurface)
            .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (syncIssues.isEmpty()) {
            Text(
                text = "音画时长自检通过：所有分镜音画时长匹配良好",
                color = HuangguoColors.EmeraldDone,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "发现 ${syncIssues.size} 个音画时长偏差分镜",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
                ChipButton(
                    label = if (isCalibratingDurations) "校准中..." else "一键校准时长",
                    selected = true,
                    enabled = !isCalibratingDurations
                ) {
                    onCalibrateShotDurations(episodeId)
                }
            }
            syncIssues.forEach { issue ->
                Text(
                    text = "• 镜 #${issue.shotIndex}：视频 ${issue.videoDurationSec}s / 配音 ${String.format(Locale.US, "%.1f", issue.audioDurationSec)}s（偏差 ${String.format(Locale.US, "%+.1f", issue.deltaSec)}s）",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleOmnichannelDeliveryPanel(
    currentEp: Episode,
    episodes: List<Episode>,
    shots: List<StoryboardShot>,
    isExportingAudiobook: Boolean,
    onExportAudiobook: (episodeId: String) -> Unit,
    isExportingWebVtt: Boolean,
    onExportWebVtt: (episodeId: String) -> Unit,
    showImportSrtPanel: Boolean,
    onToggleImportSrtPanel: () -> Unit,
    importSrtDraft: String,
    onImportSrtDraftChange: (String) -> Unit,
    isImportingEditedSrt: Boolean,
    onPickSrtFile: () -> Unit,
    onConfirmImportSrt: (episodeId: String, content: String) -> Unit,
    isExportingStoryboardHtml: Boolean,
    onExportStoryboardHtml: (episodeId: String) -> Unit,
    isExportingMultiJianying: Boolean,
    onExportMultiChapterJianying: (episodeIds: List<String>) -> Unit,
    showCustomCoverPanel: Boolean,
    onToggleCustomCoverPanel: () -> Unit,
    customCoverTitle: String,
    onCustomCoverTitleChange: (String) -> Unit,
    customCoverSubtitle: String,
    onCustomCoverSubtitleChange: (String) -> Unit,
    customCoverBadge: String,
    onCustomCoverBadgeChange: (String) -> Unit,
    isGeneratingCustomCover: Boolean,
    onConfirmGenerateCustomCover: (title: String, subtitle: String, badge: String) -> Unit,
    isBuildingPublishKit: Boolean,
    onBuildPublishMetadataKit: (episodeIds: List<String>) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "全渠道交付导出快捷区",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
        val targetMultiEpisodeIds = remember(episodes) {
            val exportedIds = episodes
                .filter { it.exportedVideoPath.isNotBlank() }
                .sortedBy { it.episodeNumber }
                .map { it.id }
            exportedIds.ifEmpty { episodes.sortedBy { it.episodeNumber }.map { it.id } }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ChipButton(
                label = if (isExportingAudiobook) "导出有声剧中..." else "导出有声剧 (.wav+.lrc)",
                selected = false,
                enabled = !isExportingAudiobook && shots.isNotEmpty()
            ) {
                onExportAudiobook(currentEp.id)
            }
            ChipButton(
                label = if (isExportingWebVtt) "导出VTT中..." else "导出 WebVTT (.vtt)",
                selected = false,
                enabled = !isExportingWebVtt && shots.isNotEmpty()
            ) {
                onExportWebVtt(currentEp.id)
            }
            ChipButton(
                label = if (showImportSrtPanel) "收起导入SRT" else "导入精修 SRT",
                selected = showImportSrtPanel,
                enabled = !isImportingEditedSrt
            ) {
                onToggleImportSrtPanel()
            }
            ChipButton(
                label = if (isExportingStoryboardHtml) "导出导演表中..." else "导出图文导演表 (.html)",
                selected = false,
                enabled = !isExportingStoryboardHtml && shots.isNotEmpty()
            ) {
                onExportStoryboardHtml(currentEp.id)
            }
            ChipButton(
                label = if (isExportingMultiJianying) "打包多章草稿中..." else "导出多章剪映草稿 (.zip)",
                selected = false,
                enabled = !isExportingMultiJianying && targetMultiEpisodeIds.isNotEmpty()
            ) {
                onExportMultiChapterJianying(targetMultiEpisodeIds)
            }
            ChipButton(
                label = if (showCustomCoverPanel) "收起合集封面" else "生成合集横屏封面",
                selected = showCustomCoverPanel,
                enabled = !isGeneratingCustomCover
            ) {
                onToggleCustomCoverPanel()
            }
            ChipButton(
                label = if (isBuildingPublishKit) "生成物料包中..." else "复制发布物料包",
                selected = false,
                enabled = !isBuildingPublishKit && targetMultiEpisodeIds.isNotEmpty()
            ) {
                onBuildPublishMetadataKit(targetMultiEpisodeIds)
            }
        }
        if (showImportSrtPanel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = importSrtDraft,
                    onValueChange = onImportSrtDraftChange,
                    label = { Text("粘贴精修 SRT 字幕内容") },
                    supportingText = { Text("最多 $MAX_ASSEMBLE_SRT_CHARS 字符，超限请按集拆分") },
                    minLines = 3,
                    maxLines = 6,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChipButton(
                        label = "从文件读取 .srt",
                        selected = false
                    ) {
                        onPickSrtFile()
                    }
                    ChipButton(
                        label = if (isImportingEditedSrt) "导入中..." else "确认导入精修 SRT",
                        selected = true,
                        enabled = !isImportingEditedSrt && importSrtDraft.isNotBlank() &&
                            importSrtDraft.length <= MAX_ASSEMBLE_SRT_CHARS
                    ) {
                        onConfirmImportSrt(currentEp.id, importSrtDraft)
                    }
                }
            }
        }
        if (showCustomCoverPanel) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(HuangguoColors.InsetSurface)
                    .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customCoverTitle,
                    onValueChange = onCustomCoverTitleChange,
                    label = { Text("合集封面主标题") },
                    singleLine = true,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customCoverSubtitle,
                    onValueChange = onCustomCoverSubtitleChange,
                    label = { Text("合集封面副标题") },
                    singleLine = true,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = customCoverBadge,
                    onValueChange = onCustomCoverBadgeChange,
                    label = { Text("合集封面角标文案") },
                    singleLine = true,
                    colors = studioFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    ChipButton(
                        label = if (isGeneratingCustomCover) "生成封面中..." else "确认生成合集封面",
                        selected = true,
                        enabled = !isGeneratingCustomCover && customCoverTitle.isNotBlank()
                    ) {
                        onConfirmGenerateCustomCover(
                            customCoverTitle.trim(),
                            customCoverSubtitle.trim(),
                            customCoverBadge.trim()
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleBgmAndVolumePanel(
    episodeId: String,
    scope: CoroutineScope,
    selectedBgmFile: File?,
    selectedBgmPreset: BgmMoodPreset?,
    bgmVolume: Float,
    isCopyingBgm: Boolean,
    isGeneratingBgm: Boolean,
    onGeneratingBgmChange: (Boolean) -> Unit,
    onBgmSelected: (File, BgmMoodPreset) -> Unit,
    onBgmVolumeChange: (Float) -> Unit,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = if (isGeneratingBgm) "内置情绪 BGM（生成中...）" else "内置情绪 BGM（免版权）",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(BgmMoodPreset.entries, key = { it.name }) { preset ->
                ChipButton(
                    label = preset.uiLabel(),
                    selected = selectedBgmPreset == preset && selectedBgmFile != null,
                    enabled = !isGeneratingBgm && !isCopyingBgm
                ) {
                    if (!isGeneratingBgm) {
                        scope.launch {
                            onGeneratingBgmChange(true)
                            onStatusMessage("正在生成内置情绪 BGM：${preset.uiLabel()}...")
                            try {
                                val res = onGenerateBuiltInBgm(episodeId, preset)
                                res.fold(
                                    onSuccess = { file ->
                                        onUpdateEpisodeBgmPath(episodeId, file.absolutePath)
                                        onBgmSelected(file, preset)
                                        onStatusMessage("已选用内置情绪 BGM：${preset.uiLabel()}（支持人声闪避）")
                                    },
                                    onFailure = { err ->
                                        onStatusMessage("内置情绪 BGM 生成失败：${err.message}")
                                    }
                                )
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                onStatusMessage("生成或保存内置情绪 BGM 失败：${e.message}")
                            } finally {
                                onGeneratingBgmChange(false)
                            }
                        }
                    }
                }
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "BGM音量(人声闪避)",
            color = HuangguoColors.TextSecondary,
            fontSize = 11.sp
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                "静音 0%" to 0.00f,
                "轻柔 15%" to 0.15f,
                "轻柔 20%" to 0.20f,
                "标准 25%" to 0.25f,
                "标准 30%" to 0.30f,
                "浓郁 45%" to 0.45f
            ).forEach { (label, level) ->
                ChipButton(
                    label = label,
                    selected = abs(bgmVolume - level) < 0.01f
                ) { onBgmVolumeChange(level) }
            }
        }
    }
}

@Composable
internal fun AssembleQaReportCard(
    qaReport: EpisodeQaReport
) {
    val qaIsVerified = qaReport.verdict == QaVerdict.PASSED
    val qaIsUnknown = qaReport.verdict == QaVerdict.UNKNOWN
    val qaAccent = when {
        qaIsVerified -> HuangguoColors.EmeraldDone
        qaIsUnknown -> HuangguoColors.TextMuted
        else -> Color(0xFFF59E0B)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(HuangguoColors.SurfaceDark)
            .border(
                1.dp,
                qaAccent.copy(alpha = 0.6f),
                RoundedCornerShape(12.dp)
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                // 只有已验证通过才显示“质检通过”；无法解析时必须显示“未验证”
                text = when {
                    qaIsVerified -> "质检通过"
                    qaIsUnknown -> "质检未验证"
                    else -> "质检警告"
                },
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(qaAccent)
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
            val resText = if (qaReport.width > 0 && qaReport.height > 0) {
                "${qaReport.width}x${qaReport.height}"
            } else {
                "未知分辨率"
            }
            Text(
                text = "时长 ${qaReport.durationMs}ms · $resText · ${formatQaFileSize(qaReport.fileSizeBytes)}",
                color = HuangguoColors.TextSecondary,
                fontSize = 11.sp
            )
        }
        Text(
            text = qaReport.summary,
            color = HuangguoColors.TextPrimary,
            fontSize = 12.sp
        )
        qaReport.issues.forEach { issue ->
            Text(
                text = "• $issue",
                color = if (qaIsVerified) HuangguoColors.TextMuted else HuangguoColors.WarningInk,
                fontSize = 11.sp
            )
        }
    }
}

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
                text = "剪映 / 达芬奇 / FCPX 一键导入包（FCPXML + 相对路径 media/ 素材自包含 ZIP）",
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
                                onSuccess = { onStatusMessage("已保存到系统下载目录：${recentWave8File.name}") },
                                onFailure = { err -> onStatusMessage("保存到下载失败：${err.message ?: "未知错误"}") }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MissingVoiceoverDialog(indexes: List<Int>, onDismiss: () -> Unit, onKeepOriginal: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceDark,
        title = { Text("有 ${indexes.size} 个分镜缺少配音", color = HuangguoColors.TextPrimary) },
        text = {
            Text(
                "分镜 ${indexes.joinToString("、", limit = 8, truncated = "…")} 的对白或旁白没有可用配音。" +
                    "继续将保留这些镜头的视频原声；若素材无原声，台词将无声。也可取消并先补配音。",
                color = HuangguoColors.TextSecondary
            )
        },
        confirmButton = {
            TextButton(onClick = onKeepOriginal) { Text("使用原声继续", color = HuangguoColors.MangoGold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消", color = HuangguoColors.TextSecondary) }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleBatchArchiveDialog(
    projectTitle: String,
    episodes: List<Episode>,
    onDismiss: () -> Unit,
    onConfirmBatchArchive: (List<String>) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val sortedEpisodes = remember(episodes) {
        episodes.sortedBy { it.episodeNumber }
    }
    val availableEpisodeIds = remember(sortedEpisodes) {
        sortedEpisodes.map { it.id }
    }
    var selectedBatchIdSet by remember(availableEpisodeIds) {
        mutableStateOf(availableEpisodeIds.toSet())
    }
    val orderedSelectedIds = sortedEpisodes
        .map { it.id }
        .filter { it in selectedBatchIdSet }
    val validation = remember(orderedSelectedIds, availableEpisodeIds) {
        validateBatchEpisodeSelection(
            selectedEpisodeIds = orderedSelectedIds,
            availableEpisodeIds = availableEpisodeIds
        )
    }
    val archivePreviewName = remember(projectTitle, validation.validEpisodeIds.size) {
        buildBatchArchiveFileName(
            projectTitle = projectTitle,
            episodeCount = validation.validEpisodeIds.size
        )
    }
    val exportedIdSet = remember(sortedEpisodes) {
        sortedEpisodes.filter { it.exportedVideoPath.isNotBlank() }.map { it.id }.toSet()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HuangguoColors.SurfaceDark,
        title = {
            Text(
                text = "多集批量成片与归档导出",
                color = HuangguoColors.TextPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "勾选需要批量成片并打包归档的剧集，完成后将导出归档 ZIP：",
                    color = HuangguoColors.TextSecondary,
                    fontSize = 12.sp
                )
                Text(
                    text = "缺少对白或旁白配音的镜头将使用视频原声；素材无原声时台词将无声。可取消并先补配音。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp
                )
                Text(
                    text = "归档文件名预览：$archivePreviewName",
                    color = HuangguoColors.MangoGold,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ChipButton(
                        label = "全选 (${sortedEpisodes.size})",
                        selected = sortedEpisodes.isNotEmpty() && selectedBatchIdSet.size == sortedEpisodes.size
                    ) {
                        selectedBatchIdSet = availableEpisodeIds.toSet()
                    }
                    if (exportedIdSet.isNotEmpty()) {
                        ChipButton(
                            label = "仅选已成片 (${exportedIdSet.size})",
                            selected = selectedBatchIdSet == exportedIdSet
                        ) {
                            selectedBatchIdSet = exportedIdSet
                        }
                    }
                    ChipButton(
                        label = "清空",
                        selected = selectedBatchIdSet.isEmpty()
                    ) {
                        selectedBatchIdSet = emptySet()
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    sortedEpisodes.forEach { ep ->
                        val isChecked = ep.id in selectedBatchIdSet
                        val isExported = ep.exportedVideoPath.isNotBlank()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isChecked) HuangguoColors.SurfaceElevated else HuangguoColors.InsetSurface
                                )
                                .clickable {
                                    selectedBatchIdSet = if (isChecked) {
                                        selectedBatchIdSet - ep.id
                                    } else {
                                        selectedBatchIdSet + ep.id
                                    }
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Checkbox(
                                checked = isChecked,
                                onCheckedChange = { checked ->
                                    selectedBatchIdSet = if (checked) {
                                        selectedBatchIdSet + ep.id
                                    } else {
                                        selectedBatchIdSet - ep.id
                                    }
                                },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = HuangguoColors.MangoGold,
                                    uncheckedColor = HuangguoColors.TextMuted,
                                    checkmarkColor = Color.Black
                                )
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "第${ep.episodeNumber}集 · ${ep.title.ifBlank { "未命名剧集" }}",
                                    color = HuangguoColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isExported) "已成片（可直接归档或重渲）" else "待成片（将自动合成后归档）",
                                    color = if (isExported) HuangguoColors.EmeraldDone else HuangguoColors.TextMuted,
                                    fontSize = 10.5.sp
                                )
                            }
                        }
                    }
                }
                val errorMsg = validation.errorMessage
                if (errorMsg != null) {
                    Text(
                        text = errorMsg,
                        color = HuangguoColors.WarningInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Text(
                        text = "已选 ${validation.validEpisodeIds.size} 集，确认后开始批量成片与归档导出",
                        color = HuangguoColors.EmeraldDone,
                        fontSize = 11.sp
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = validation.isValid,
                onClick = {
                    val ids = validation.validEpisodeIds
                    onDismiss()
                    onStatusMessage("已启动 ${ids.size} 集批量成片与归档导出...")
                    onConfirmBatchArchive(ids)
                }
            ) {
                Text(
                    text = "缺配音时用原声，开始批量导出 (${validation.validEpisodeIds.size})",
                    color = if (validation.isValid) HuangguoColors.MangoGold else HuangguoColors.TextMuted,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = HuangguoColors.TextSecondary)
            }
        }
    )
}
