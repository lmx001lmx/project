package com.huangguo.drama.ui.workbench

import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class StudioExportJobTracker {
    var activeJob by mutableStateOf<Job?>(null)
        private set

    val hasActiveJob: Boolean
        get() = activeJob?.isActive == true

    fun track(job: Job) {
        activeJob = job
    }

    fun clearIfSame(job: Job?) {
        if (job == null || activeJob === job) {
            activeJob = null
        }
    }

    fun cancelActive(): Boolean {
        val current = activeJob
        activeJob = null
        if (current != null && current.isActive) {
            current.cancel()
            return true
        }
        return false
    }
}

internal fun CoroutineScope.enqueueStudioWork(session: ProjectStudioSessionState, action: suspend () -> String) {
    launch {
        session.statusBanner = try {
            action()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            "后台任务未入队：${e.message ?: "未知错误"}"
        }
    }
}

internal class ProjectStudioSessionState {
    var statusBanner by mutableStateOf<String?>(null)
    var isGeneratingScript by mutableStateOf(false)
    var isImportingNovel by mutableStateOf(false)
    var isImportingNovelFile by mutableStateOf(false)
    var isImportingAudioFirst by mutableStateOf(false)
    var isAdaptingFaithfully by mutableStateOf(false)
    var isBatchAdaptingFaithfully by mutableStateOf(false)
    var isExtractingStoryBible by mutableStateOf(false)
    var isMergingLongFilm by mutableStateOf(false)
    var isBuildingChapterTimestamps by mutableStateOf(false)
    var lastLongFilmOutput by mutableStateOf<Pair<File, File>?>(null)
    var lastLongFilmPath by mutableStateOf<String?>(null)
    var isUpdatingNovelSource by mutableStateOf(false)
    var isInsertingShot by mutableStateOf(false)
    var isExportingMarkdown by mutableStateOf(false)
    var isExportingLongFilmToGallery by mutableStateOf(false)
    var isCleaningCache by mutableStateOf(false)
    var isContinuingNextEpisode by mutableStateOf(false)
    var isInspectingQa by mutableStateOf(false)
    var qaReportsByEpisode by mutableStateOf<Map<String, EpisodeQaReport>>(emptyMap())
    var isExportingBackup by mutableStateOf(false)
    var lastProjectBackup by mutableStateOf<ProjectBackupSummary?>(null)
    var isSplittingEpisode by mutableStateOf(false)
    var isMergingEpisodeWithNext by mutableStateOf(false)
    var isAutoAssigningVoices by mutableStateOf(false)
    var isMergingCharacters by mutableStateOf(false)
    var isExportingPortableZip by mutableStateOf(false)
    var lastPortableZipFile by mutableStateOf<File?>(null)
    var isBatchGenerating by mutableStateOf(false)
    var isBatchGeneratingAssets by mutableStateOf(false)
    var isAutoProducingAll by mutableStateOf(false)
    var activeVoicePlayer by mutableStateOf<MediaPlayer?>(null)
    var isAssembling by mutableStateOf(false)
    var isExportingJianying by mutableStateOf(false)
    var isExportingSrt by mutableStateOf(false)
    var isPublishing by mutableStateOf(false)
    var isReorderingShots by mutableStateOf(false)
    var isGeneratingCover by mutableStateOf(false)
    var isExportingZip by mutableStateOf(false)
    var busyShotActions by mutableStateOf(emptySet<String>())
    var busyAssetActions by mutableStateOf(emptySet<String>())
    var mergeProgress by mutableIntStateOf(0)
    var isAnalyzingFidelity by mutableStateOf(false)
    var fidelityReportsByEpisode by mutableStateOf<Map<String, NovelFidelityReport>>(emptyMap())
    var isUpdatingStoryMemory by mutableStateOf(false)
    var isBatchDeletingEpisodes by mutableStateOf(false)
    var isSavingGlossary by mutableStateOf(false)
    var isCleaningUnusedAssets by mutableStateOf(false)
    var compiledPromptsByShot by mutableStateOf<Map<String, CompiledPromptPreview>>(emptyMap())
    var isInspectingSync by mutableStateOf(false)
    var isCalibratingDurations by mutableStateOf(false)
    var syncIssuesByEpisode by mutableStateOf<Map<String, List<AudioVideoSyncIssue>>>(emptyMap())
    var isExportingAudiobook by mutableStateOf(false)
    var isExportingWebVtt by mutableStateOf(false)
    var isImportingEditedSrt by mutableStateOf(false)
    var isExportingStoryboardHtml by mutableStateOf(false)
    var isExportingMultiJianying by mutableStateOf(false)
    var isGeneratingCustomCover by mutableStateOf(false)
    var isBuildingPublishKit by mutableStateOf(false)
    var turnaroundCharacterIds by mutableStateOf<Set<String>>(emptySet())
    var styleControls by mutableStateOf(ProjectStyleControls())
    var characterVoiceSpeeds by mutableStateOf<Map<String, Float>>(emptyMap())
    var isSavingSnapshot by mutableStateOf(false)
    var isRestoringSnapshot by mutableStateOf(false)
    var isBatchReplacing by mutableStateOf(false)
    var isSavingStyleControls by mutableStateOf(false)
    var isExtractingContinuity by mutableStateOf(false)
    var proExportStatus by mutableStateOf(ProExportStatusUi())
    var isExportingStoryboardPdf by mutableStateOf(false)
    var isAutoCastingVoices by mutableStateOf(false)
    var isApplyingStyleTemplate by mutableStateOf(false)
    var isExportingStyleTemplate by mutableStateOf(false)
    var isUndoingOrRedoingShot by mutableStateOf(false)
    var isRunningPromptLint by mutableStateOf(false)
    var isAnalyzingPacing by mutableStateOf(false)
    var lastWave8ExportFile by mutableStateOf<File?>(null)
    var lastWave8ExportLabel by mutableStateOf("")
    val exportJobTracker = StudioExportJobTracker()
    var lastFinishingSubtitleConfig by mutableStateOf(SubtitleBurnInConfig())
    var lastFinishingTransitionPreset by mutableStateOf(TransitionDurationPreset.STANDARD)
    var lastFinishingWatermarkConfig by mutableStateOf(WatermarkConfig())
    var lastFinishingCoverAspect by mutableStateOf(CoverAspectPreset.LANDSCAPE_16_9)
}

internal class ProjectStudioEpisodeState {
    var preview by mutableStateOf<StudioPreview?>(null)
    var lastExportedSrtFile by mutableStateOf<File?>(null)
    var lastCoverPosterFile by mutableStateOf<File?>(null)
    var lastJianyingZipFile by mutableStateOf<File?>(null)
    var episodeReviewNotes by mutableStateOf<List<ShotReviewNote>>(emptyList())
    var episodeSnapshots by mutableStateOf<List<EpisodeSnapshot>>(emptyList())
    var batchReplacePreview by mutableStateOf<BatchReplacePreview?>(null)
}
