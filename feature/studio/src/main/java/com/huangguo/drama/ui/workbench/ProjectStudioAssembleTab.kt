package com.huangguo.drama.ui.workbench

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.data.EpisodeAssemblyOptions
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import kotlinx.coroutines.CoroutineScope
import java.io.File

@Composable
internal fun ProjectStudioAssembleTabHost(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onOpenTheater: () -> Unit,
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    lockedShotIds: Set<String>,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    onInspectAudioVideoSync: (suspend (episodeId: String) -> List<AudioVideoSyncIssue>)? = null,
    onCalibrateShotDurations: (suspend (episodeId: String) -> Result<Int>)? = null,
    onExportAudiobook: (suspend (episodeId: String) -> Result<Pair<File, File>>)? = null,
    onExportWebVtt: (suspend (episodeId: String) -> Result<File>)? = null,
    onImportEditedSrt: (suspend (episodeId: String, srtContent: String) -> Result<Int>)? = null,
    onExportStoryboardHtml: (suspend (episodeId: String) -> Result<File>)? = null,
    onExportMultiChapterJianying: (suspend (projectId: String, episodeIds: List<String>) -> Result<File>)? = null,
    onGenerateCustomLongFilmCover: (suspend (projectId: String, customTitle: String, customSubtitle: String, badgeText: String) -> Result<File>)? = null,
    onBuildPublishMetadataKit: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onAssembleEpisodePro: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onRenderingActiveChanged: ((Boolean) -> Unit)? = null,
    episodeProgressById: Map<String, EpisodeShotProgressRow>,
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions,
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    selectedEpisodeId: String,
    selectEpisode: (String) -> Unit,
    onReframeEpisodeVideo: (targetAspect: String) -> Unit = {},
    onReframeEpisodeVideoWithMode: ((targetAspect: String, mode: ReframeMode) -> Unit)? = null,
    onExportFcpXmlPackageZip: () -> Unit = {},
    onEnqueueBackgroundAssemble: () -> Unit = {},
    onEnqueueBackgroundMergeLongFilm: (List<String>) -> Unit = {},
    onBatchAssembleAndArchiveEpisodes: (List<String>) -> Unit = {},
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
    finishingState: AssembleFinishingUiState? = null,
    onRenderEpisode: (suspend (String, Boolean, EpisodeAssemblyOptions, File?, (Int) -> Unit) -> Result<String>)? = null,
    onQueueEpisodeRender: ((String, Boolean, EpisodeAssemblyOptions) -> Unit)? = null,
    onFinishingStateChange: ((AssembleFinishingUiState) -> Unit)? = null
) {
    val clipboardManager = LocalClipboardManager.current
    val effectiveFinishingState: AssembleFinishingUiState
    val updateFinishingState: (AssembleFinishingUiState) -> Unit
    if (finishingState != null) {
        effectiveFinishingState = finishingState
        updateFinishingState = onFinishingStateChange ?: {}
    } else {
        val currentEpForDefaults = episodes.firstOrNull { it.id == selectedEpisodeId }
        var localFinishingState by rememberSaveable(
            project.id,
            selectedEpisodeId,
            stateSaver = AssembleFinishingUiStateSaver
        ) {
            mutableStateOf(
                AssembleFinishingUiState.defaultFor(
                    projectTitle = project.title,
                    projectAspectRatio = project.aspectRatio,
                    episodeCount = episodes.size,
                    episodeBurnSubtitles = currentEpForDefaults?.burnSubtitles ?: true
                )
            )
        }
        var syncedDefaultCoverSubtitle by remember(project.id, selectedEpisodeId) {
            mutableStateOf("共 ${episodes.size} 章完整合集")
        }
        var syncedEpisodeBurnSubtitles by remember(project.id, selectedEpisodeId) {
            mutableStateOf(currentEpForDefaults?.burnSubtitles)
        }
        LaunchedEffect(project.id, selectedEpisodeId, episodes.size, currentEpForDefaults?.burnSubtitles) {
            val targetSubtitle = "共 ${episodes.size} 章完整合集"
            val currentState = localFinishingState
            var updated = currentState
            if (episodes.isNotEmpty() &&
                (currentState.customCoverSubtitle == syncedDefaultCoverSubtitle ||
                    currentState.customCoverSubtitle == "共 0 章完整合集" ||
                    currentState.customCoverSubtitle.isBlank()) &&
                currentState.customCoverSubtitle != targetSubtitle
            ) {
                updated = updated.copy(customCoverSubtitle = targetSubtitle)
            }
            if (episodes.isNotEmpty()) {
                syncedDefaultCoverSubtitle = targetSubtitle
            }
            val epBurn = currentEpForDefaults?.burnSubtitles
            if (epBurn != null) {
                val prevSynced = syncedEpisodeBurnSubtitles
                val isUneditedBurn = (prevSynced == null && currentState.burnSubtitles) ||
                    (prevSynced != null && currentState.burnSubtitles == prevSynced)
                if (isUneditedBurn && currentState.burnSubtitles != epBurn) {
                    updated = updated.copy(burnSubtitles = epBurn)
                }
                syncedEpisodeBurnSubtitles = epBurn
            }
            if (updated != currentState) {
                localFinishingState = updated
            }
        }
        effectiveFinishingState = localFinishingState
        updateFinishingState = { updated ->
            if (onFinishingStateChange != null) {
                onFinishingStateChange(updated)
            } else {
                localFinishingState = updated
            }
        }
    }
    AssembleAndPublishTab(
        projectTitle = project.title,
        projectAspectRatio = project.aspectRatio,
        characters = characters,
        episodes = episodes,
        selectedEpisodeId = selectedEpisodeId,
        isMergingLongFilm = session.isMergingLongFilm,
        lastLongFilmOutput = session.lastLongFilmOutput,
        lastLongFilmPath = session.lastLongFilmPath,
        isExportingLongFilmToGallery = session.isExportingLongFilmToGallery,
        onExportLongFilmToGallery = assembleWiringOnExportLongFilmToGallery(
            onExportLongFilmToGallery,
            scope,
            session,
        ),
        isExportingMarkdown = session.isExportingMarkdown,
        onExportStoryboardMarkdown = assembleWiringOnExportStoryboardMarkdown(
            project,
            onExportStoryboardMarkdown,
            scope,
            session,
        ),
        onMergeChaptersToLongFilm = assembleWiringOnMergeChaptersToLongFilm(
            project,
            onMergeChaptersToLongFilm,
            onRenderingActiveChanged,
            scope,
            session,
        ),
        isBuildingChapterTimestamps = session.isBuildingChapterTimestamps,
        onBuildLongFilmChapters = assembleWiringOnBuildLongFilmChapters(
            project,
            onBuildLongFilmChapters,
            scope,
            session,
            clipboardManager,
        ),
        isCleaningCache = session.isCleaningCache,
        onCleanupProjectCache = assembleWiringOnCleanupProjectCache(
            project,
            onCleanupProjectCache,
            scope,
            session,
        ),
        onSelectEpisode = selectEpisode,
        episodeProgressById = episodeProgressById,
        shots = allShots.filter { it.episodeId == selectedEpisodeId }.sortedBy { it.shotIndex },
        lockedShotIds = lockedShotIds,
        isMerging = session.isAssembling,
        isExportingJianying = session.isExportingJianying,
        isExportingSrt = session.isExportingSrt,
        isGeneratingCover = session.isGeneratingCover,
        isExportingZip = session.isExportingZip,
        isPublishing = session.isPublishing,
        mergeProgress = session.mergeProgress,
        onPreviewSequence = { episodeState.preview = it },
        hasActiveExportJob = session.exportJobTracker.hasActiveJob,
        onCancelExport = assembleWiringOnCancelExport(
            session,
        ),
        onAssemble = assembleWiringOnAssemble(
            onAssembleEpisode,
            onAssembleEpisodeWithBgmVolume,
            onAssembleEpisodeWithOptions,
            onAssembleEpisodeFull,
            onAssembleEpisodePro,
            onRenderingActiveChanged,
            onAssembleEpisodeWithCache,
            scope,
            session,
            onRenderEpisode,
        ),
        lastExportedSrtFile = episodeState.lastExportedSrtFile,
        lastCoverPosterFile = episodeState.lastCoverPosterFile,
        lastJianyingZipFile = episodeState.lastJianyingZipFile,
        onGenerateBuiltInBgm = onGenerateBuiltInBgm,
        onStatusMessage = { msg -> session.statusBanner = msg },
        onExportSrt = assembleWiringOnExportSrt(
            onExportEpisodeSrt,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        onExportJianying = assembleWiringOnExportJianying(
            onExportJianyingDraft,
            scope,
            session,
        ),
        onPublish = assembleWiringOnPublish(
            onPublishToTheater,
            scope,
            session,
        ),
        onGenerateCoverPoster = assembleWiringOnGenerateCoverPoster(
            project,
            onGenerateCoverPoster,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        onUpdateSubtitleStyle = assembleWiringOnUpdateSubtitleStyle(
            onUpdateEpisodeSubtitleStyle,
            scope,
            session,
        ),
        onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
        onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
        onExportJianyingZip = assembleWiringOnExportJianyingZip(
            onExportJianyingZip,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        onUpdateShotTimeline = assembleWiringOnUpdateShotTimeline(
            onUpdateShotTimeline,
            scope,
            session,
        ),
        onReorderShots = assembleWiringOnReorderShots(
            allShots,
            onReorderShot,
            scope,
            session,
        ),
        isExportingPortableZip = session.isExportingPortableZip,
        lastPortableZipFile = session.lastPortableZipFile,
        onExportPortableZip = assembleWiringOnExportPortableZip(
            project,
            onExportPortableZip,
            scope,
            session,
        ),
        isExportingBackup = session.isExportingBackup,
        lastProjectBackup = session.lastProjectBackup,
        onExportProjectBackup = assembleWiringOnExportProjectBackup(
            project,
            onExportProjectBackup,
            scope,
            session,
        ),
        isInspectingQa = session.isInspectingQa,
        qaReport = session.qaReportsByEpisode[selectedEpisodeId],
        onInspectQa = assembleWiringOnInspectQa(
            onInspectExportedEpisode,
            scope,
            session,
        ),
        isInspectingSync = session.isInspectingSync,
        isCalibratingDurations = session.isCalibratingDurations,
        syncIssues = session.syncIssuesByEpisode[selectedEpisodeId],
        onInspectAudioVideoSync = assembleWiringOnInspectAudioVideoSync(
            onInspectAudioVideoSync,
            scope,
            session,
        ),
        onCalibrateShotDurations = assembleWiringOnCalibrateShotDurations(
            onCalibrateShotDurations,
            scope,
            session,
        ),
        isExportingAudiobook = session.isExportingAudiobook,
        onExportAudiobook = assembleWiringOnExportAudiobook(
            onExportAudiobook,
            scope,
            session,
        ),
        isExportingWebVtt = session.isExportingWebVtt,
        onExportWebVtt = assembleWiringOnExportWebVtt(
            onExportWebVtt,
            scope,
            session,
        ),
        isImportingEditedSrt = session.isImportingEditedSrt,
        onImportEditedSrt = assembleWiringOnImportEditedSrt(
            onImportEditedSrt,
            scope,
            session,
        ),
        isExportingStoryboardHtml = session.isExportingStoryboardHtml,
        onExportStoryboardHtml = assembleWiringOnExportStoryboardHtml(
            onExportStoryboardHtml,
            scope,
            session,
        ),
        isExportingMultiJianying = session.isExportingMultiJianying,
        onExportMultiChapterJianying = assembleWiringOnExportMultiChapterJianying(
            project,
            onExportMultiChapterJianying,
            scope,
            session,
        ),
        isGeneratingCustomCover = session.isGeneratingCustomCover,
        onGenerateCustomLongFilmCover = assembleWiringOnGenerateCustomLongFilmCover(
            project,
            onGenerateCustomLongFilmCover,
            scope,
            session,
        ),
        isBuildingPublishKit = session.isBuildingPublishKit,
        onBuildPublishMetadataKit = assembleWiringOnBuildPublishMetadataKit(
            project,
            onBuildPublishMetadataKit,
            scope,
            session,
            clipboardManager,
        ),
        onAddQuickReviewNote = assembleWiringOnAddQuickReviewNote(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        reviewNotes = episodeState.episodeReviewNotes,
        onAddQuickReviewNoteWithTimestamp = assembleWiringOnAddQuickReviewNoteWithTimestamp(
            project,
            wave2Actions,
            scope,
            session,
            episodeState,
            selectedEpisodeId,
        ),
        loadFilmPlayback = wave2Actions.loadFilmPlayback,
        captureFilmFrame = assembleWiringCaptureFilmFrame(
            wave2Actions,
            scope,
            session,
        ),
        proExportStatus = session.proExportStatus,
        selectedPublishPlatform = wave3Actions.selectedPublishPlatform,
        onSelectPublishPlatform = wave3Actions.onSelectPublishPlatform,
        isExportingStoryboardPdf = session.isExportingStoryboardPdf,
        onExportFcpXml = assembleWiringOnExportFcpXml(
            wave3Actions,
            scope,
            session,
        ),
        onExportProjectFcpxml = assembleWiringOnExportProjectFcpxml(
            project,
            wave3Actions,
            scope,
            session,
        ),
        onExportAssSubtitles = assembleWiringOnExportAssSubtitles(
            wave3Actions,
            scope,
            session,
        ),
        onGeneratePublishPack = assembleWiringOnGeneratePublishPack(
            project,
            wave3Actions,
            scope,
            session,
        ),
        onExportStoryboardPdf = assembleWiringOnExportStoryboardPdf(
            wave3Actions,
            scope,
            session,
        ),
        onOpenTheater = onOpenTheater,
        onReframeEpisodeVideo = onReframeEpisodeVideo,
        onReframeEpisodeVideoWithMode = onReframeEpisodeVideoWithMode,
        lastWave8ExportFile = session.lastWave8ExportFile,
        lastWave8ExportLabel = session.lastWave8ExportLabel,
        onExportFcpXmlPackageZip = onExportFcpXmlPackageZip,
        onEnqueueBackgroundAssemble = onQueueEpisodeRender ?: { _, _, _ -> onEnqueueBackgroundAssemble() },
        onEnqueueBackgroundMergeLongFilm = onEnqueueBackgroundMergeLongFilm,
        onBatchAssembleAndArchiveEpisodes = onBatchAssembleAndArchiveEpisodes,
        onUpdateEpisodeDefaultTransition = assembleWiringOnUpdateEpisodeDefaultTransition(
            scope,
            session,
            onUpdateEpisodeDefaultTransition,
        ),
        onGenerateCoverPosterWithAspect = assembleWiringOnGenerateCoverPosterWithAspect(
            scope,
            session,
            episodeState,
            onGenerateCoverPosterWithAspect,
        ),
        onFinishingConfigChanged = onFinishingConfigChanged,
        finishingState = effectiveFinishingState,
        onFinishingStateChange = updateFinishingState,
    )
}
