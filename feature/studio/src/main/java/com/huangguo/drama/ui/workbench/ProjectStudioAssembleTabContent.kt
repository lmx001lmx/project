package com.huangguo.drama.ui.workbench

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.copyBounded
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.data.EpisodeFinishingOptions
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_ASSEMBLE_BGM_BYTES = 256L * 1024 * 1024

private enum class AssemblyRequest { EXPORT, BACKGROUND }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssembleAndPublishTab(
    projectTitle: String = "",
    projectAspectRatio: String = VideoAspectRatio.LANDSCAPE_16_9.ratio,
    characters: List<CharacterAsset> = emptyList(),
    episodes: List<Episode>,
    selectedEpisodeId: String,
    isMergingLongFilm: Boolean = false,
    lastLongFilmOutput: Pair<File, File>? = null,
    lastLongFilmPath: String? = null,
    isExportingLongFilmToGallery: Boolean = false,
    onExportLongFilmToGallery: (videoPath: String, displayTitle: String) -> Unit = { _, _ -> },
    isExportingMarkdown: Boolean = false,
    onExportStoryboardMarkdown: (episodeId: String) -> Unit = {},
    onMergeChaptersToLongFilm: (List<String>) -> Unit = {},
    isBuildingChapterTimestamps: Boolean = false,
    onBuildLongFilmChapters: (List<String>) -> Unit = {},
    isCleaningCache: Boolean = false,
    onCleanupProjectCache: () -> Unit = {},
    onSelectEpisode: (String) -> Unit,
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    shots: List<StoryboardShot>,
    lockedShotIds: Set<String> = emptySet(),
    isMerging: Boolean,
    isExportingJianying: Boolean,
    isExportingSrt: Boolean,
    isGeneratingCover: Boolean,
    isExportingZip: Boolean,
    isPublishing: Boolean,
    mergeProgress: Int,
    onPreviewSequence: (StudioPreview) -> Unit,
    lastExportedSrtFile: File?,
    lastCoverPosterFile: File?,
    lastJianyingZipFile: File?,
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File>,
    onStatusMessage: (String) -> Unit,
    onAssemble: (
        episodeId: String,
        burnSubtitles: Boolean,
        bgmFile: File?,
        options: EpisodeAssemblyOptions
    ) -> Unit,
    onExportSrt: (episodeId: String) -> Unit,
    onExportJianying: (episodeId: String) -> Unit,
    onPublish: (episodeId: String) -> Unit,
    onGenerateCoverPoster: (episodeId: String) -> Unit,
    onUpdateSubtitleStyle: (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onExportJianyingZip: (episodeId: String, bgmFile: File?) -> Unit,
    onUpdateShotTimeline: (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onReorderShots: (episodeId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    isExportingPortableZip: Boolean = false,
    lastPortableZipFile: File? = null,
    onExportPortableZip: () -> Unit = {},
    isExportingBackup: Boolean = false,
    lastProjectBackup: ProjectBackupSummary? = null,
    onExportProjectBackup: () -> Unit = {},
    isInspectingQa: Boolean = false,
    qaReport: EpisodeQaReport? = null,
    onInspectQa: (episodeId: String) -> Unit = {},
    isInspectingSync: Boolean = false,
    isCalibratingDurations: Boolean = false,
    syncIssues: List<AudioVideoSyncIssue>? = null,
    onInspectAudioVideoSync: (episodeId: String) -> Unit = {},
    onCalibrateShotDurations: (episodeId: String) -> Unit = {},
    isExportingAudiobook: Boolean = false,
    onExportAudiobook: (episodeId: String) -> Unit = {},
    isExportingWebVtt: Boolean = false,
    onExportWebVtt: (episodeId: String) -> Unit = {},
    isImportingEditedSrt: Boolean = false,
    onImportEditedSrt: (episodeId: String, srtContent: String) -> Unit = { _, _ -> },
    isExportingStoryboardHtml: Boolean = false,
    onExportStoryboardHtml: (episodeId: String) -> Unit = {},
    isExportingMultiJianying: Boolean = false,
    onExportMultiChapterJianying: (episodeIds: List<String>) -> Unit = {},
    isGeneratingCustomCover: Boolean = false,
    onGenerateCustomLongFilmCover: (customTitle: String, customSubtitle: String, badgeText: String) -> Unit = { _, _, _ -> },
    isBuildingPublishKit: Boolean = false,
    onBuildPublishMetadataKit: (episodeIds: List<String>) -> Unit = {},
    onAddQuickReviewNote: ((shotId: String, tag: ReviewIssueTag, comment: String) -> Unit)? = null,
    reviewNotes: List<ShotReviewNote> = emptyList(),
    onAddQuickReviewNoteWithTimestamp: ((shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> Unit)? = null,
    loadFilmPlayback: (suspend (String, Long) -> FilmPlayback?)? = null,
    captureFilmFrame: ((FilmPlayback, String, Long) -> Unit)? = null,
    proExportStatus: ProExportStatusUi = ProExportStatusUi(),
    selectedPublishPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    onSelectPublishPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    isExportingStoryboardPdf: Boolean = false,
    hasActiveExportJob: Boolean = false,
    onCancelExport: () -> Unit = {},
    onExportFcpXml: (episodeId: String) -> Unit = {},
    onExportProjectFcpxml: (() -> Unit)? = null,
    onExportAssSubtitles: (episodeId: String) -> Unit = {},
    onGeneratePublishPack: (episodeId: String) -> Unit = {},
    onExportStoryboardPdf: (episodeId: String) -> Unit = {},
    onOpenTheater: () -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit = {},
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)? = null,
    lastWave8ExportFile: File? = null,
    lastWave8ExportLabel: String = "",
    onExportFcpXmlPackageZip: () -> Unit = {},
    onEnqueueBackgroundAssemble: (String, Boolean, EpisodeAssemblyOptions) -> Unit,
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: ((episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: ((episodeId: String, preset: CoverAspectPreset) -> Unit)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
    finishingState: AssembleFinishingUiState = AssembleFinishingUiState.defaultFor(
        projectTitle = projectTitle,
        projectAspectRatio = projectAspectRatio,
        episodeCount = episodes.size,
        episodeBurnSubtitles = episodes.firstOrNull { it.id == selectedEpisodeId }?.burnSubtitles ?: true
    ),
    onFinishingStateChange: (AssembleFinishingUiState) -> Unit = {}
) {
    val currentEp = episodes.firstOrNull { it.id == selectedEpisodeId }
    var playback by remember(currentEp?.id, currentEp?.exportedAt, currentEp?.exportedVideoPath, shots) {
        mutableStateOf<FilmPlayback?>(null)
    }
    LaunchedEffect(currentEp?.id, currentEp?.exportedAt, currentEp?.exportedVideoPath, shots) {
        if (currentEp != null && currentEp.exportedVideoPath.isNotBlank()) {
            playback = loadFilmPlayback?.invoke(currentEp.id, currentEp.exportedAt)
        }
    }
    val film = playback
    val capture: ((String, Long) -> Unit)? = if (film != null && captureFilmFrame != null) {
        { shotId, filmMs -> captureFilmFrame(film, shotId, filmMs) }
    } else null
    val exportedEpisodes = episodes.filter { it.exportedVideoPath.isNotBlank() }.sortedBy { it.episodeNumber }
    val exportedEpisodeIds = exportedEpisodes.map { it.id }
    var excludedMergeIds by remember(projectTitle) { mutableStateOf(emptySet<String>()) }
    val selectedMergeIds = exportedEpisodeIds.filterNot { it in excludedMergeIds }
    var mediaReadiness by remember(currentEp?.id, shots) { mutableStateOf(AssembleMediaReadinessSnapshot()) }
    LaunchedEffect(currentEp?.id, shots) {
        mediaReadiness = withContext(Dispatchers.IO) {
            computeAssembleMediaReadiness(shots)
        }
    }
    val previewClips = remember(shots, characters) { buildStudioPreviewClips(shots, characters) }
    val readyClips = remember(previewClips, mediaReadiness.readyClipShotIds) {
        previewClips.filter { it.shotId in mediaReadiness.readyClipShotIds }
    }
    val audioReadyCount = mediaReadiness.audioReadyCount
    var exportArtifacts by remember(currentEp?.id) { mutableStateOf(AssembleExportArtifactsSnapshot()) }
    LaunchedEffect(
        currentEp?.id,
        currentEp?.exportedVideoPath,
        lastExportedSrtFile?.absolutePath,
        lastCoverPosterFile?.absolutePath,
        lastJianyingZipFile?.absolutePath,
        isMerging,
        isExportingSrt,
        isGeneratingCover,
        isExportingZip
    ) {
        exportArtifacts = withContext(Dispatchers.IO) {
            computeAssembleExportArtifactsSnapshot(
                exportedVideoPath = currentEp?.exportedVideoPath.orEmpty(),
                lastExportedSrtFile = lastExportedSrtFile,
                lastCoverPosterFile = lastCoverPosterFile,
                lastJianyingZipFile = lastJianyingZipFile
            )
        }
    }
    val burnSubtitles = finishingState.burnSubtitles
    val enableSuspenseEndCard = finishingState.enableSuspenseEndCard
    val enableChapterTitleCard = finishingState.enableChapterTitleCard
    val selectedColorGrade = finishingState.selectedColorGrade
    val selectedQualityPreset = finishingState.selectedQualityPreset
    val selectedReframeMode = finishingState.selectedReframeMode
    val watermarkText = finishingState.watermarkText
    val reuseCachedIfUnchanged = finishingState.reuseCachedIfUnchanged
    val showImportSrtPanel = finishingState.showImportSrtPanel
    val importSrtDraft = finishingState.importSrtDraft
    val showCustomCoverPanel = finishingState.showCustomCoverPanel
    val showBatchArchiveDialog = finishingState.showBatchArchiveDialog
    val customCoverTitle = finishingState.customCoverTitle
    val customCoverSubtitle = finishingState.customCoverSubtitle
    val customCoverBadge = finishingState.customCoverBadge
    var selectedBgmFile by remember(currentEp?.id) { mutableStateOf<File?>(null) }
    var loadingBgm by remember(currentEp?.id) { mutableStateOf(true) }
    var isCopyingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    var isGeneratingBgm by remember(currentEp?.id) { mutableStateOf(false) }
    val bgmBusy = loadingBgm || isCopyingBgm || isGeneratingBgm
    val selectedBgmPreset = finishingState.selectedBgmPreset
    val bgmVolume = finishingState.bgmVolume
    var selectedTimelineShotId by remember(currentEp?.id) { mutableStateOf(shots.firstOrNull()?.id) }
    var previewPositionMs by remember(currentEp?.id) { mutableLongStateOf(0L) }
    var inlineSeekRequest by remember(currentEp?.id) { mutableStateOf<Pair<Long, Long>?>(null) }
    var inlineSeekToken by remember(currentEp?.id) { mutableLongStateOf(0L) }
    val showFinishingControls = finishingState.showFinishingControls
    val subtitleBurnInConfig = finishingState.subtitleBurnInConfig
    val selectedTransitionPreset = finishingState.selectedTransitionPreset
    val episodeDefaultTransition = finishingState.episodeDefaultTransition
    val watermarkCorner = finishingState.watermarkCorner
    val selectedCoverAspect = finishingState.selectedCoverAspect
    var assemblyRequest by remember(currentEp?.id, shots) { mutableStateOf<AssemblyRequest?>(null) }
    var missingVoiceovers by remember(currentEp?.id, shots) { mutableStateOf(emptyList<Int>()) }
    fun startAssembly(request: AssemblyRequest, allowOriginal: Boolean = false) {
        assemblyRequest = null
        missingVoiceovers = emptyList()
        if (currentEp == null) return
        val options = EpisodeAssemblyOptions(
            finishing = EpisodeFinishingOptions(subtitleBurnInConfig.normalized(), selectedTransitionPreset,
                WatermarkConfig(watermarkText.trim(), watermarkCorner, finishingState.watermarkOpacity)),
            bgmVolume = bgmVolume, includeCliffhangerEndCard = enableSuspenseEndCard,
            includeChapterTitleCard = enableChapterTitleCard, filmColorGrade = selectedColorGrade,
            qualityPreset = selectedQualityPreset, reuseCachedIfUnchanged = reuseCachedIfUnchanged,
            requireVoiceover = !allowOriginal, expectedBgmPath = selectedBgmFile?.absolutePath.orEmpty()
        )
        when (request) {
            AssemblyRequest.BACKGROUND -> onEnqueueBackgroundAssemble(currentEp.id, burnSubtitles, options)
            AssemblyRequest.EXPORT -> onAssemble(currentEp.id, burnSubtitles, selectedBgmFile, options)
        }
    }
    // 点击时重新检查文件，避免预览加载后配音已被删除；切集或分镜变化会取消此次请求。
    LaunchedEffect(currentEp?.id, shots, assemblyRequest) {
        val request = assemblyRequest ?: return@LaunchedEffect
        val missing = withContext(Dispatchers.IO) { missingVoiceoverIndexes(shots) }
        if (missing.isEmpty()) startAssembly(request) else missingVoiceovers = missing
    }
    val pendingRequest = assemblyRequest
    if (pendingRequest != null && missingVoiceovers.isNotEmpty()) {
        MissingVoiceoverDialog(
            indexes = missingVoiceovers,
            onDismiss = { assemblyRequest = null; missingVoiceovers = emptyList() },
            onKeepOriginal = { startAssembly(pendingRequest, allowOriginal = true) }
        )
    }
    LaunchedEffect(
        subtitleBurnInConfig,
        selectedTransitionPreset,
        watermarkText,
        watermarkCorner,
        finishingState.watermarkOpacity,
        selectedCoverAspect
    ) {
        onFinishingConfigChanged?.invoke(
            subtitleBurnInConfig.normalized(),
            selectedTransitionPreset,
            WatermarkConfig(text = watermarkText.trim(), corner = watermarkCorner, opacity = finishingState.watermarkOpacity),
            selectedCoverAspect
        )
    }
    LaunchedEffect(shots) {
        if (selectedTimelineShotId == null || shots.none { it.id == selectedTimelineShotId }) {
            selectedTimelineShotId = shots.firstOrNull()?.id
            previewPositionMs = 0L
        }
    }
    fun editingShotAt(positionMs: Long): String? = if (film != null) {
        film.locate(positionMs)?.shotId ?: selectedTimelineShotId
    } else resolveShotIdAtPositionMs(shots, positionMs, selectedTimelineShotId)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(currentEp?.id) {
        val episodeId = currentEp?.id
        val path = if (episodeId.isNullOrBlank()) {
            ""
        } else {
            try {
                onLoadEpisodeBgmPath(episodeId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ""
            }
        }
        selectedBgmFile = withContext(Dispatchers.IO) {
            runCatching {
                path.takeIf { it.isNotBlank() }
                    ?.let(::File)
                    ?.takeIf { it.exists() && it.isFile && it.length() > 0L }
            }.getOrNull()
        }
        loadingBgm = false
    }
    val latestFinishingState by rememberUpdatedState(finishingState)
    val latestEpisodeId by rememberUpdatedState(currentEp?.id)
    val bgmPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !bgmBusy && currentEp != null) {
            val episodeId = currentEp.id
            scope.launch {
                isCopyingBgm = true
                var unclaimed: File? = null
                try {
                    val copied = withContext(Dispatchers.IO) {
                        val bgmDir = File(context.filesDir, "episode_bgm")
                        if (!bgmDir.exists()) bgmDir.mkdirs()
                        val displayName = runCatching {
                            context.contentResolver.query(
                                uri,
                                arrayOf(OpenableColumns.DISPLAY_NAME),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                            }
                        }.getOrNull()
                        val extension = resolveBgmExtension(displayName, context.contentResolver.getType(uri))
                        val safeId = episodeId.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
                        val dest = File.createTempFile("bgm_${safeId}_", ".$extension", bgmDir)
                        unclaimed = dest
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            dest.outputStream().use { out -> copyBounded(input, out, MAX_ASSEMBLE_BGM_BYTES) }
                        } ?: error("无法打开配乐文件")
                        dest
                    }
                    if (episodeId != latestEpisodeId) return@launch
                    onUpdateEpisodeBgmPath(episodeId, copied.absolutePath)
                    unclaimed = null
                    if (episodeId == latestEpisodeId) {
                        selectedBgmFile = copied
                        onFinishingStateChange(latestFinishingState.copy(selectedBgmPreset = null))
                        onStatusMessage("已导入本地配乐：${copied.name}（支持人声闪避）")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage("读取本地 BGM 失败：${e.message}")
                } finally {
                    unclaimed?.let { file ->
                        withContext(NonCancellable + Dispatchers.IO) { runCatching { file.delete() } }
                    }
                    isCopyingBgm = false
                }
            }
        }
    }

    val srtFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val episodeId = currentEp?.id
            scope.launch {
                val text = try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use(::readAssembleSrt)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onStatusMessage(e.message ?: "读取 SRT 文件失败")
                    return@launch
                }
                if (episodeId != latestEpisodeId) return@launch
                if (!text.isNullOrBlank()) {
                    onFinishingStateChange(latestFinishingState.copy(importSrtDraft = text, showImportSrtPanel = true))
                    onStatusMessage("已读取 SRT 文件（${text.length} 字符），点击「确认导入精修 SRT」回填分镜")
                } else {
                    onStatusMessage("读取 SRT 文件失败或内容为空")
                }
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (episodes.isNotEmpty()) {
            item(key = "episode_quick_nav_assemble") {
                EpisodeQuickNavigatorBar(
                    episodes = episodes,
                    selectedEpisodeId = selectedEpisodeId,
                    onSelectEpisode = onSelectEpisode,
                    onStatusMessage = onStatusMessage,
                    episodeProgressById = episodeProgressById
                )
            }
        }

        if (currentEp != null) {
            item(key = "inline_cinema_preview_${currentEp.id}_${currentEp.exportedAt}") {
                InlineCinemaPreviewPlayer(
                    videoPath = currentEp.exportedVideoPath,
                    film = film,
                    aspectRatio = projectAspectRatio,
                    title = if (projectTitle.isNotBlank()) {
                        "$projectTitle · 第${currentEp.episodeNumber}集 ${currentEp.title}"
                    } else {
                        "第${currentEp.episodeNumber}集 ${currentEp.title}"
                    },
                    currentShotId = film?.locate(previewPositionMs)?.shotId.orEmpty(),
                    clips = previewClips,
                    onAddQuickReviewNote = onAddQuickReviewNote,
                    seekRequest = inlineSeekRequest,
                    onPositionChanged = { posMs ->
                        previewPositionMs = posMs
                        selectedTimelineShotId = editingShotAt(posMs)
                    },
                    onAddQuickReviewNoteWithTimestamp = onAddQuickReviewNoteWithTimestamp,
                    reviewNotes = reviewNotes,
                    onCaptureFilmFrame = capture
                )
            }
            item(key = "long_film_and_cache_actions") {
                AssembleLongFilmAndCacheCard(
                    projectTitle = projectTitle,
                    episodes = episodes,
                    exportedEpisodes = exportedEpisodes,
                    selectedMergeIds = selectedMergeIds,
                    onMergeSelectionChange = { selected ->
                        excludedMergeIds = exportedEpisodeIds.toSet() - selected
                    },
                    isMerging = isMerging,
                    isMergingLongFilm = isMergingLongFilm,
                    isBuildingChapterTimestamps = isBuildingChapterTimestamps,
                    isCleaningCache = isCleaningCache,
                    hasActiveExportJob = hasActiveExportJob,
                    lastLongFilmOutput = lastLongFilmOutput,
                    lastLongFilmPath = lastLongFilmPath,
                    isExportingLongFilmToGallery = isExportingLongFilmToGallery,
                    onMergeChaptersToLongFilm = onMergeChaptersToLongFilm,
                    onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
                    onBuildLongFilmChapters = onBuildLongFilmChapters,
                    onCleanupProjectCache = onCleanupProjectCache,
                    onCancelExport = onCancelExport,
                    onExportLongFilmToGallery = onExportLongFilmToGallery
                )
            }
            if (shots.isNotEmpty()) {
                item(key = "visual_timeline_${currentEp.id}") {
                    VisualTimelineCard(
                        shots = shots,
                        selectedShotId = selectedTimelineShotId,
                        hasBgm = selectedBgmFile != null,
                        onSelectShot = { shotId ->
                            selectedTimelineShotId = shotId
                            val startMs = film?.plan?.shots?.find { it.id == shotId }?.startMs ?: resolveShotStartPositionMs(shots, shotId)
                            previewPositionMs = startMs
                            inlineSeekToken += 1L
                            inlineSeekRequest = startMs to inlineSeekToken
                        },
                        onUpdateTrimAndOffset = { shotId, trimStartMs, trimEndMs, audioOffsetMs ->
                            onUpdateShotTimeline(shotId, trimStartMs, trimEndMs, audioOffsetMs)
                        },
                        onMoveShot = { fromIndex, toIndex ->
                            onReorderShots(currentEp.id, fromIndex, toIndex)
                        },
                        lockedShotIds = lockedShotIds,
                        currentPositionMs = previewPositionMs,
                        film = film,
                        onSeekToMs = { posMs ->
                            previewPositionMs = posMs
                            selectedTimelineShotId = editingShotAt(posMs)
                            inlineSeekToken += 1L
                            inlineSeekRequest = posMs to inlineSeekToken
                        },
                        bgmFile = selectedBgmFile,
                        bgmVolume = bgmVolume
                    )
                }
            }
            item(key = "assemble_delivery_${currentEp.id}") {
                AssembleDeliverySummaryCard(
                    currentEp = currentEp,
                    readyClips = readyClips,
                    shots = shots,
                    audioReadyCount = audioReadyCount,
                    selectedQualityPreset = selectedQualityPreset,
                    finishingState = finishingState,
                    onFinishingStateChange = onFinishingStateChange,
                    onStatusMessage = onStatusMessage
                )
            }
            item(key = "assemble_actions_${currentEp.id}") {
                AssembleMainActionsCard(
                    currentEp = currentEp,
                    readyClips = readyClips,
                    isMerging = isMerging,
                    mergeProgress = mergeProgress,
                    hasActiveExportJob = hasActiveExportJob,
                    onCancelExport = onCancelExport,
                    reuseCachedIfUnchanged = reuseCachedIfUnchanged,
                    finishingState = finishingState,
                    onFinishingStateChange = onFinishingStateChange,
                    onStatusMessage = onStatusMessage,
                    bgmBusy = bgmBusy,
                    assemblyRequestPending = assemblyRequest != null,
                    onRequestExport = { assemblyRequest = AssemblyRequest.EXPORT },
                    onPreviewSequence = onPreviewSequence,
                    selectedBgmFile = selectedBgmFile,
                    bgmVolume = bgmVolume,
                    exportArtifacts = exportArtifacts,
                    isPublishing = isPublishing,
                    onPublish = onPublish,
                    onOpenTheater = onOpenTheater,
                    qaReport = qaReport,
                    lastProjectBackup = lastProjectBackup
                )
            }

            item(key = "appearance_${currentEp.id}") {
                AssembleAppearanceCard(
                    currentEp = currentEp,
                    burnSubtitles = burnSubtitles,
                    enableSuspenseEndCard = enableSuspenseEndCard,
                    enableChapterTitleCard = enableChapterTitleCard,
                    selectedColorGrade = selectedColorGrade,
                    selectedBgmFile = selectedBgmFile,
                    watermarkText = watermarkText,
                    finishingState = finishingState,
                    onFinishingStateChange = onFinishingStateChange,
                    onStatusMessage = onStatusMessage,
                    onUpdateSubtitleStyle = onUpdateSubtitleStyle,
                    isCopyingBgm = isCopyingBgm,
                    bgmBusy = bgmBusy,
                    onPickBgm = { bgmPicker.launch(arrayOf("audio/*")) },
                    selectedBgmPreset = selectedBgmPreset,
                    bgmVolume = bgmVolume,
                    loadingBgm = loadingBgm,
                    isGeneratingBgm = isGeneratingBgm,
                    onGeneratingBgmChange = { isGeneratingBgm = it },
                    onSelectedBgmFileChange = { selectedBgmFile = it },
                    assemblyRequestPending = assemblyRequest != null,
                    scope = scope,
                    latestEpisodeId = latestEpisodeId,
                    latestFinishingState = latestFinishingState,
                    onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                    onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath
                )
            }
            item(key = "delivery_tools_${currentEp.id}") {
                AssembleDeliveryToolsCard(
                    currentEp = currentEp,
                    projectAspectRatio = projectAspectRatio,
                    episodes = episodes,
                    shots = shots,
                    exportArtifacts = exportArtifacts,
                    context = context,
                    lastExportedSrtFile = lastExportedSrtFile,
                    lastCoverPosterFile = lastCoverPosterFile,
                    lastJianyingZipFile = lastJianyingZipFile,
                    selectedBgmFile = selectedBgmFile,
                    previewClips = previewClips,
                    film = film,
                    capture = capture,
                    isExportingSrt = isExportingSrt,
                    isExportingJianying = isExportingJianying,
                    isGeneratingCover = isGeneratingCover,
                    isExportingZip = isExportingZip,
                    isExportingMarkdown = isExportingMarkdown,
                    isExportingBackup = isExportingBackup,
                    isExportingPortableZip = isExportingPortableZip,
                    isInspectingQa = isInspectingQa,
                    qaReport = qaReport,
                    isInspectingSync = isInspectingSync,
                    syncIssues = syncIssues,
                    isCalibratingDurations = isCalibratingDurations,
                    lastProjectBackup = lastProjectBackup,
                    lastPortableZipFile = lastPortableZipFile,
                    onStatusMessage = onStatusMessage,
                    onPreviewSequence = onPreviewSequence,
                    onExportSrt = onExportSrt,
                    onExportJianying = onExportJianying,
                    onGenerateCoverPoster = onGenerateCoverPoster,
                    onExportJianyingZip = onExportJianyingZip,
                    onInspectQa = onInspectQa,
                    onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                    onExportProjectBackup = onExportProjectBackup,
                    onExportPortableZip = onExportPortableZip,
                    onInspectAudioVideoSync = onInspectAudioVideoSync,
                    onCalibrateShotDurations = onCalibrateShotDurations,
                    isExportingAudiobook = isExportingAudiobook,
                    onExportAudiobook = onExportAudiobook,
                    isExportingWebVtt = isExportingWebVtt,
                    onExportWebVtt = onExportWebVtt,
                    showImportSrtPanel = showImportSrtPanel,
                    importSrtDraft = importSrtDraft,
                    isImportingEditedSrt = isImportingEditedSrt,
                    onPickSrtFile = { srtFilePicker.launch(arrayOf("application/x-subrip", "text/plain", "*/*")) },
                    isExportingStoryboardHtml = isExportingStoryboardHtml,
                    onExportStoryboardHtml = onExportStoryboardHtml,
                    isExportingMultiJianying = isExportingMultiJianying,
                    onExportMultiChapterJianying = onExportMultiChapterJianying,
                    showCustomCoverPanel = showCustomCoverPanel,
                    customCoverTitle = customCoverTitle,
                    customCoverSubtitle = customCoverSubtitle,
                    customCoverBadge = customCoverBadge,
                    isGeneratingCustomCover = isGeneratingCustomCover,
                    onGenerateCustomLongFilmCover = onGenerateCustomLongFilmCover,
                    isBuildingPublishKit = isBuildingPublishKit,
                    onBuildPublishMetadataKit = onBuildPublishMetadataKit,
                    finishingState = finishingState,
                    onFinishingStateChange = onFinishingStateChange,
                    onImportEditedSrt = onImportEditedSrt
                )
            }
            item(key = "advanced_post_production_disclosure_${currentEp.id}") {
                AssembleAdvancedPostProductionDisclosureCard(
                    expanded = showFinishingControls,
                    onToggleExpanded = { onFinishingStateChange(finishingState.copy(showFinishingControls = !showFinishingControls)) },
                    currentEp = currentEp,
                    projectAspectRatio = projectAspectRatio,
                    episodes = episodes,
                    shots = shots,
                    context = context,
                    scope = scope,
                    isMerging = isMerging,
                    isMergingLongFilm = isMergingLongFilm,
                    isGeneratingCover = isGeneratingCover,
                    subtitleBurnInConfig = subtitleBurnInConfig,
                    onSubtitleBurnInConfigChange = { onFinishingStateChange(finishingState.copy(subtitleBurnInConfig = it)) },
                    selectedTransitionPreset = selectedTransitionPreset,
                    onTransitionPresetChange = { onFinishingStateChange(finishingState.copy(selectedTransitionPreset = it)) },
                    episodeDefaultTransition = episodeDefaultTransition,
                    onEpisodeDefaultTransitionChange = { onFinishingStateChange(finishingState.copy(episodeDefaultTransition = it)) },
                    onUpdateEpisodeDefaultTransition = onUpdateEpisodeDefaultTransition,
                    watermarkCorner = watermarkCorner,
                    onWatermarkCornerChange = { onFinishingStateChange(finishingState.copy(watermarkCorner = it)) },
                    watermarkOpacity = finishingState.watermarkOpacity,
                    onWatermarkOpacityChange = { onFinishingStateChange(finishingState.copy(watermarkOpacity = it)) },
                    selectedCoverAspect = selectedCoverAspect,
                    onCoverAspectChange = { onFinishingStateChange(finishingState.copy(selectedCoverAspect = it)) },
                    onGenerateCoverPosterWithAspect = onGenerateCoverPosterWithAspect,
                    onGenerateCoverPoster = onGenerateCoverPoster,
                    selectedReframeMode = selectedReframeMode,
                    onReframeModeChange = { onFinishingStateChange(finishingState.copy(selectedReframeMode = it)) },
                    onReframeEpisodeVideo = onReframeEpisodeVideo,
                    onReframeEpisodeVideoWithMode = onReframeEpisodeVideoWithMode,
                    lastWave8ExportFile = lastWave8ExportFile,
                    lastWave8ExportLabel = lastWave8ExportLabel,
                    onExportFcpXmlPackageZip = onExportFcpXmlPackageZip,
                    onEnqueueBackgroundAssemble = {
                        if (bgmBusy) onStatusMessage("配乐正在加载或保存，请稍后再试")
                        else if (assemblyRequest == null) assemblyRequest = AssemblyRequest.BACKGROUND
                    },
                    selectedMergeIds = selectedMergeIds,
                    onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
                    showBatchArchiveDialog = showBatchArchiveDialog,
                    onOpenBatchArchiveDialog = { onFinishingStateChange(finishingState.copy(showBatchArchiveDialog = true)) },
                    isExportingStoryboardPdf = isExportingStoryboardPdf,
                    onExportStoryboardPdf = onExportStoryboardPdf,
                    proExportStatus = proExportStatus,
                    selectedPublishPlatform = selectedPublishPlatform,
                    onSelectPublishPlatform = onSelectPublishPlatform,
                    onExportFcpXml = onExportFcpXml,
                    onExportProjectFcpxml = onExportProjectFcpxml,
                    onExportAssSubtitles = onExportAssSubtitles,
                    onGeneratePublishPack = onGeneratePublishPack,
                    onStatusMessage = onStatusMessage
                )
            }
        } else {
            item(key = "empty_assemble_ep") {
                Text(
                    text = "暂无可合成剧集，请先在「剧本拆解」生成分集并出片",
                    color = HuangguoColors.TextMuted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        }
    }

    if (showBatchArchiveDialog) {
        AssembleBatchArchiveDialog(
            projectTitle = projectTitle,
            episodes = episodes,
            onDismiss = { onFinishingStateChange(finishingState.copy(showBatchArchiveDialog = false)) },
            onConfirmBatchArchive = onBatchAssembleAndArchiveEpisodes,
            onStatusMessage = onStatusMessage
        )
    }
}
