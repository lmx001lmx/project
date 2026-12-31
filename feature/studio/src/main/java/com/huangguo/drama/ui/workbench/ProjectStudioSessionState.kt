package com.huangguo.drama.ui.workbench

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.domain.NovelFidelityReport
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
        val previous = activeJob
        if (previous != null && previous !== job && previous.isActive) {
            previous.cancel()
        }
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
    var isAdaptingFaithfully by mutableStateOf(false)
    var foregroundBatch by mutableStateOf<ForegroundBatch?>(null)
    val isBatchAdaptingFaithfully: Boolean get() = foregroundBatch != null
    var batchDetails by mutableStateOf<String?>(null)
    val canAdapt: Boolean get() = !isAdaptingFaithfully && !isGeneratingScript && !isImportingNovel && !isImportingNovelFile
    var isExtractingStoryBible by mutableStateOf(false)
    var isUpdatingNovelSource by mutableStateOf(false)
    var isExportingMarkdown by mutableStateOf(false)
    var isCleaningCache by mutableStateOf(false)
    var isContinuingNextEpisode by mutableStateOf(false)
    var isInspectingQa by mutableStateOf(false)
    var qaReportsByEpisode by mutableStateOf<Map<String, String>>(emptyMap())
    var isExportingBackup by mutableStateOf(false)
    var lastProjectBackup by mutableStateOf<ProjectBackupSummary?>(null)
    var isSplittingEpisode by mutableStateOf(false)
    var isMergingEpisodeWithNext by mutableStateOf(false)
    var isMergingCharacters by mutableStateOf(false)
    var isExportingPortableZip by mutableStateOf(false)
    var lastPortableZipFile by mutableStateOf<File?>(null)
    var batchGeneratingEpisodeIds by mutableStateOf(emptySet<String>())
    val isBatchGenerating: Boolean
        get() = batchGeneratingEpisodeIds.isNotEmpty()
    var isBatchGeneratingAssets by mutableStateOf(false)
    var isReorderingShots by mutableStateOf(false)
    var busyShotActions by mutableStateOf(emptySet<String>())
    var busyAssetActions by mutableStateOf(emptySet<String>())
    var isAnalyzingFidelity by mutableStateOf(false)
    var fidelityReportsByEpisode by mutableStateOf<Map<String, NovelFidelityReport>>(emptyMap())
    var isUpdatingStoryMemory by mutableStateOf(false)
    var isBatchDeletingEpisodes by mutableStateOf(false)
    var isSavingGlossary by mutableStateOf(false)
    var isCleaningUnusedAssets by mutableStateOf(false)
    var compiledPromptsByShot by mutableStateOf<Map<String, CompiledPromptPreview>>(emptyMap())
    var turnaroundCharacterIds by mutableStateOf<Set<String>>(emptySet())
    var turnaroundFilePaths by mutableStateOf<Map<String, String>>(emptyMap())
    var styleControls by mutableStateOf(ProjectStyleControls())
    var isSavingSnapshot by mutableStateOf(false)
    var isRestoringSnapshot by mutableStateOf(false)
    var isBatchReplacing by mutableStateOf(false)
    var isSavingStyleControls by mutableStateOf(false)
    var isExtractingContinuity by mutableStateOf(false)
    var isApplyingStyleTemplate by mutableStateOf(false)
    var isExportingStyleTemplate by mutableStateOf(false)
    var isUndoingOrRedoingShot by mutableStateOf(false)
    var isRunningPromptLint by mutableStateOf(false)
    var isAnalyzingPacing by mutableStateOf(false)
    val exportJobTracker = StudioExportJobTracker()
}

internal data class ShotPreview(val number: Int, val path: String)

internal class ProjectStudioEpisodeState {
    var preview by mutableStateOf<ShotPreview?>(null)
    var episodeReviewNotes by mutableStateOf<List<ShotReviewNote>>(emptyList())
    var episodeSnapshots by mutableStateOf<List<EpisodeSnapshot>>(emptyList())
    var batchReplacePreview by mutableStateOf<BatchReplacePreview?>(null)
}
