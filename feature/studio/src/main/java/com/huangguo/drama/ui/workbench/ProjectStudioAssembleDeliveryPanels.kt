package com.huangguo.drama.ui.workbench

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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.huangguo.drama.ui.theme.HuangguoColors
import java.io.File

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
                    text = "待成片剧集使用默认参数自动合成，需要完整视频和配音。仅全部成功时生成 ZIP。",
                    color = HuangguoColors.WarningInk,
                    fontSize = 12.sp
                )
                Text(
                    text = "项目：$projectTitle · 每集独立命名，合并打包",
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
                                    text = if (isExported) "已成片（文件缺失时重新合成）" else "待成片（将自动合成后归档）",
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
