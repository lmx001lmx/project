package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.SubtitleStylePreset
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.ui.components.DirectorDisclosureCard
import kotlinx.coroutines.CoroutineScope
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleAppearanceCard(
    currentEp: Episode,
    burnSubtitles: Boolean,
    enableSuspenseEndCard: Boolean,
    enableChapterTitleCard: Boolean,
    selectedColorGrade: FilmColorGrade,
    selectedBgmFile: File?,
    watermarkText: String,
    finishingState: AssembleFinishingUiState,
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit,
    onStatusMessage: (String) -> Unit,
    onUpdateSubtitleStyle: (String, String) -> Unit,
    isCopyingBgm: Boolean,
    bgmBusy: Boolean,
    onPickBgm: () -> Unit,
    selectedBgmPreset: BgmMoodPreset?,
    bgmVolume: Float,
    loadingBgm: Boolean,
    isGeneratingBgm: Boolean,
    onGeneratingBgmChange: (Boolean) -> Unit,
    onSelectedBgmFileChange: (File?) -> Unit,
    assemblyRequestPending: Boolean,
    scope: CoroutineScope,
    latestEpisodeId: String?,
    latestFinishingState: AssembleFinishingUiState,
    onGenerateBuiltInBgm: suspend (String, BgmMoodPreset) -> Result<File>,
    onUpdateEpisodeBgmPath: suspend (String, String) -> Unit,
) {
    DirectorDisclosureCard(
        title = "画面、字幕与配乐",
        summary = "${selectedColorGrade.label} · ${if (burnSubtitles) "烧录字幕" else "无烧录字幕"} · " +
            "${if (watermarkText.isBlank()) "无水印" else "已加水印"} · ${if (selectedBgmFile == null) "无配乐" else "已选配乐"}"
    ) {
        OutlinedTextField(
            value = watermarkText,
            onValueChange = { onFinishingStateChange(finishingState.copy(watermarkText = it)) },
            label = { Text("角落水印文案（选填，如 @工作室名）") },
            singleLine = true,
            colors = studioFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ChipButton(
                label = if (burnSubtitles) "烧录影视字幕：开" else "烧录影视字幕：关",
                selected = burnSubtitles
            ) { onFinishingStateChange(finishingState.copy(burnSubtitles = !burnSubtitles)) }
            val activeSubtitlePreset = SubtitleStylePreset.fromId(currentEp.subtitleStyleId)
            SubtitleStylePreset.entries.forEach { preset ->
                ChipButton(
                    label = "字幕：${preset.label}",
                    selected = activeSubtitlePreset == preset
                ) {
                    onUpdateSubtitleStyle(currentEp.id, preset.id)
                }
            }
            ChipButton(
                label = if (enableChapterTitleCard) "章节片头卡：开" else "章节片头卡：关",
                selected = enableChapterTitleCard
            ) {
                val next = !enableChapterTitleCard
                onFinishingStateChange(finishingState.copy(enableChapterTitleCard = next))
                onStatusMessage(
                    if (next) "已开启章节片头卡（片头自动叠加章名标题卡）"
                    else "已关闭章节片头卡"
                )
            }
            ChipButton(
                label = if (enableSuspenseEndCard) "片尾悬念尾卡：开" else "片尾悬念尾卡：关",
                selected = enableSuspenseEndCard
            ) {
                val next = !enableSuspenseEndCard
                onFinishingStateChange(finishingState.copy(enableSuspenseEndCard = next))
                onStatusMessage(
                    if (next) "已开启片尾悬念尾卡（成片末尾自动叠加下集悬念卡）"
                    else "已关闭片尾悬念尾卡"
                )
            }
            ChipButton(
                label = "胶片调色：${selectedColorGrade.label}",
                selected = selectedColorGrade != FilmColorGrade.NATURAL
            ) {
                val grades = FilmColorGrade.entries
                val nextIdx = (grades.indexOf(selectedColorGrade) + 1) % grades.size
                val nextGrade = grades[nextIdx]
                onFinishingStateChange(finishingState.copy(selectedColorGrade = nextGrade))
                onStatusMessage("胶片调色已切换：${nextGrade.label}")
            }
            ChipButton(
                label = when {
                    isCopyingBgm -> "导入BGM中..."
                    selectedBgmFile != null -> "BGM已选✓"
                    else -> "选本地BGM"
                },
                selected = selectedBgmFile != null,
                enabled = !bgmBusy && !assemblyRequestPending
            ) { onPickBgm() }
        }
        AssembleBgmAndVolumePanel(
            episodeId = currentEp.id,
            scope = scope,
            selectedBgmFile = selectedBgmFile,
            selectedBgmPreset = selectedBgmPreset,
            bgmVolume = bgmVolume,
            isCopyingBgm = isCopyingBgm || loadingBgm || assemblyRequestPending,
            isGeneratingBgm = isGeneratingBgm,
            onGeneratingBgmChange = onGeneratingBgmChange,
            onBgmSelected = { file, preset ->
                if (currentEp.id == latestEpisodeId) {
                    onSelectedBgmFileChange(file)
                    onFinishingStateChange(latestFinishingState.copy(selectedBgmPreset = preset))
                }
            },
            onBgmVolumeChange = { onFinishingStateChange(finishingState.copy(bgmVolume = it)) },
            onGenerateBuiltInBgm = onGenerateBuiltInBgm,
            onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
            onStatusMessage = onStatusMessage
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleDeliveryToolsCard(
    currentEp: Episode,
    projectAspectRatio: String,
    episodes: List<Episode>,
    shots: List<StoryboardShot>,
    exportArtifacts: AssembleExportArtifactsSnapshot,
    context: android.content.Context,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    selectedBgmFile: File?,
    previewClips: List<PreviewClip>,
    film: FilmPlayback?,
    capture: ((String, Long) -> Unit)?,
    isExportingSrt: Boolean,
    isExportingJianying: Boolean,
    isGeneratingCover: Boolean,
    isExportingZip: Boolean,
    isExportingMarkdown: Boolean,
    isExportingBackup: Boolean,
    isExportingPortableZip: Boolean,
    isInspectingQa: Boolean,
    qaReport: EpisodeQaReport?,
    isInspectingSync: Boolean,
    syncIssues: List<AudioVideoSyncIssue>?,
    isCalibratingDurations: Boolean,
    lastProjectBackup: ProjectBackupSummary?,
    lastPortableZipFile: File?,
    onStatusMessage: (String) -> Unit,
    onPreviewSequence: (StudioPreview) -> Unit,
    onExportSrt: (String) -> Unit,
    onExportJianying: (String) -> Unit,
    onGenerateCoverPoster: (String) -> Unit,
    onExportJianyingZip: (String, File?) -> Unit,
    onInspectQa: (String) -> Unit,
    onExportStoryboardMarkdown: (String) -> Unit,
    onExportProjectBackup: () -> Unit,
    onExportPortableZip: () -> Unit,
    onInspectAudioVideoSync: (String) -> Unit,
    onCalibrateShotDurations: (String) -> Unit,
    isExportingAudiobook: Boolean,
    onExportAudiobook: (String) -> Unit,
    isExportingWebVtt: Boolean,
    onExportWebVtt: (String) -> Unit,
    showImportSrtPanel: Boolean,
    importSrtDraft: String,
    isImportingEditedSrt: Boolean,
    onPickSrtFile: () -> Unit,
    isExportingStoryboardHtml: Boolean,
    onExportStoryboardHtml: (String) -> Unit,
    isExportingMultiJianying: Boolean,
    onExportMultiChapterJianying: (List<String>) -> Unit,
    showCustomCoverPanel: Boolean,
    customCoverTitle: String,
    customCoverSubtitle: String,
    customCoverBadge: String,
    isGeneratingCustomCover: Boolean,
    onGenerateCustomLongFilmCover: (String, String, String) -> Unit,
    isBuildingPublishKit: Boolean,
    onBuildPublishMetadataKit: (List<String>) -> Unit,
    finishingState: AssembleFinishingUiState,
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit,
    onImportEditedSrt: (String, String) -> Unit,
) {
    DirectorDisclosureCard(
        title = "交付、质检与工程备份",
        summary = "分享成片、字幕文件、封面、剪映草稿与跨设备工程包"
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ChipButton(
                label = if (isExportingSrt) "导出SRT中..." else "导出 SRT 字幕",
                selected = false,
                enabled = shots.isNotEmpty() && !isExportingSrt
            ) { onExportSrt(currentEp.id) }
            ChipButton(
                label = if (isExportingJianying) "导出中..." else "导出剪映草稿包",
                selected = false,
                enabled = shots.isNotEmpty() && !isExportingJianying
            ) { onExportJianying(currentEp.id) }
            val exportedMp4File = currentEp.exportedVideoPath
                .takeIf { it.isNotBlank() }
                ?.let { File(it) }
            val hasExportedMp4 = exportArtifacts.hasExportedMp4
            val hasExportedSrt = exportArtifacts.hasExportedSrt
            ChipButton(
                label = "分享成片 MP4",
                selected = hasExportedMp4
            ) {
                shareFileWithSystem(
                    context = context,
                    file = exportedMp4File,
                    mimeType = "video/mp4",
                    chooserTitle = "分享成片 MP4",
                    missingFileMessage = "尚未生成可分享的成片 MP4，请先点击「合成导出 MP4」",
                    onStatusMessage = onStatusMessage
                )
            }
            if (hasExportedMp4 && exportedMp4File != null) {
                ChipButton(
                    label = "预览成片 MP4",
                    selected = true
                ) {
                    onPreviewSequence(StudioPreview(previewClips, renderedVideoPath = exportedMp4File.absolutePath,
                        film = film, captureFilmFrame = capture))
                }
            }
            ChipButton(
                label = "分享 SRT 字幕",
                selected = hasExportedSrt
            ) {
                shareFileWithSystem(
                    context = context,
                    file = lastExportedSrtFile,
                    mimeType = "application/x-subrip",
                    chooserTitle = "分享 SRT 字幕",
                    missingFileMessage = "尚未导出 SRT 字幕，请先点击「导出 SRT 字幕」",
                    onStatusMessage = onStatusMessage
                )
            }
            val hasCoverPoster = exportArtifacts.hasCoverPoster
            val hasJianyingZip = exportArtifacts.hasJianyingZip
            ChipButton(
                label = if (isGeneratingCover) "生成海报中..." else "生成 $projectAspectRatio 封面海报",
                selected = false,
                enabled = !isGeneratingCover
            ) { onGenerateCoverPoster(currentEp.id) }
            ChipButton(
                label = "分享封面海报",
                selected = hasCoverPoster
            ) {
                shareFileWithSystem(
                    context = context,
                    file = lastCoverPosterFile,
                    mimeType = "image/png",
                    chooserTitle = "分享 $projectAspectRatio 封面海报",
                    missingFileMessage = "尚未生成 $projectAspectRatio 封面海报，请先点击「生成 $projectAspectRatio 封面海报」",
                    onStatusMessage = onStatusMessage
                )
            }
            ChipButton(
                label = if (isExportingZip) "打包ZIP中..." else "打包剪映草稿 ZIP",
                selected = false,
                enabled = shots.isNotEmpty() && !isExportingZip
            ) { onExportJianyingZip(currentEp.id, selectedBgmFile) }
            ChipButton(
                label = "分享草稿 ZIP",
                selected = hasJianyingZip
            ) {
                shareFileWithSystem(
                    context = context,
                    file = lastJianyingZipFile,
                    mimeType = "application/zip",
                    chooserTitle = "分享剪映草稿 ZIP",
                    missingFileMessage = "尚未打包剪映草稿 ZIP，请先点击「打包剪映草稿 ZIP」",
                    onStatusMessage = onStatusMessage
                )
            }
            ChipButton(
                label = if (isInspectingQa) "质检验收中..." else "成片质检验收",
                selected = qaReport?.passed == true,
                enabled = !isInspectingQa
            ) {
                onInspectQa(currentEp.id)
            }
            ChipButton(
                label = if (isExportingMarkdown) "导出脚本中..." else "导出分镜脚本 (.md)",
                selected = false,
                enabled = !isExportingMarkdown
            ) {
                onExportStoryboardMarkdown(currentEp.id)
            }
            ChipButton(
                label = if (isExportingBackup) "导出备份中..." else "导出项目工程备份 (.json)",
                selected = lastProjectBackup != null,
                enabled = !isExportingBackup
            ) {
                onExportProjectBackup()
            }
            ChipButton(
                label = if (isExportingPortableZip) "导出工程包中..." else "导出跨设备工程包 (.zip)",
                selected = lastPortableZipFile != null,
                enabled = !isExportingPortableZip
            ) {
                onExportPortableZip()
            }
            ChipButton(
                label = if (isInspectingSync) "音画自检中..." else "音画时长自检与校准",
                selected = syncIssues != null,
                enabled = !isInspectingSync && shots.isNotEmpty()
            ) {
                onInspectAudioVideoSync(currentEp.id)
            }
        }
        if (syncIssues != null) {
            AssembleAudioVideoSyncDiagnosticsCard(
                episodeId = currentEp.id,
                syncIssues = syncIssues,
                isCalibratingDurations = isCalibratingDurations,
                onCalibrateShotDurations = onCalibrateShotDurations
            )
        }
        AssembleOmnichannelDeliveryPanel(
            currentEp = currentEp,
            episodes = episodes,
            shots = shots,
            isExportingAudiobook = isExportingAudiobook,
            onExportAudiobook = onExportAudiobook,
            isExportingWebVtt = isExportingWebVtt,
            onExportWebVtt = onExportWebVtt,
            showImportSrtPanel = showImportSrtPanel,
            onToggleImportSrtPanel = { onFinishingStateChange(finishingState.copy(showImportSrtPanel = !showImportSrtPanel)) },
            importSrtDraft = importSrtDraft,
            onImportSrtDraftChange = { text ->
                if (text.length > MAX_ASSEMBLE_SRT_CHARS) onStatusMessage(SRT_TOO_LARGE)
                else onFinishingStateChange(finishingState.copy(importSrtDraft = text))
            },
            isImportingEditedSrt = isImportingEditedSrt,
            onPickSrtFile = onPickSrtFile,
            onConfirmImportSrt = { epId, content ->
                onFinishingStateChange(finishingState.copy(showImportSrtPanel = false))
                onImportEditedSrt(epId, content)
            },
            isExportingStoryboardHtml = isExportingStoryboardHtml,
            onExportStoryboardHtml = onExportStoryboardHtml,
            isExportingMultiJianying = isExportingMultiJianying,
            onExportMultiChapterJianying = onExportMultiChapterJianying,
            showCustomCoverPanel = showCustomCoverPanel,
            onToggleCustomCoverPanel = { onFinishingStateChange(finishingState.copy(showCustomCoverPanel = !showCustomCoverPanel)) },
            customCoverTitle = customCoverTitle,
            onCustomCoverTitleChange = { onFinishingStateChange(finishingState.copy(customCoverTitle = it)) },
            customCoverSubtitle = customCoverSubtitle,
            onCustomCoverSubtitleChange = { onFinishingStateChange(finishingState.copy(customCoverSubtitle = it)) },
            customCoverBadge = customCoverBadge,
            onCustomCoverBadgeChange = { onFinishingStateChange(finishingState.copy(customCoverBadge = it)) },
            isGeneratingCustomCover = isGeneratingCustomCover,
            onConfirmGenerateCustomCover = { title, subtitle, badge ->
                onFinishingStateChange(finishingState.copy(showCustomCoverPanel = false))
                onGenerateCustomLongFilmCover(title, subtitle, badge)
            },
            isBuildingPublishKit = isBuildingPublishKit,
            onBuildPublishMetadataKit = onBuildPublishMetadataKit
        )
    }
}
