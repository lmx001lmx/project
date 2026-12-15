package com.huangguo.drama.ui.workbench

import com.huangguo.drama.runCatchingCancellable
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import com.huangguo.drama.data.remote.AutoProductionProgress
import com.huangguo.drama.data.remote.AutoProductionSummary
import com.huangguo.drama.data.remote.MultiEpisodeProductionReport
import com.huangguo.drama.data.remote.PreflightCheckItem
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.huangguo.drama.data.AudioVideoSyncIssue
import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.ProjectBackupSummary
import com.huangguo.drama.data.ProjectGlossaryConfig
import com.huangguo.drama.data.ShotTakeRecord
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.data.UnusedProjectAssets
import com.huangguo.drama.data.local.EpisodeShotProgressRow
import com.huangguo.drama.data.remote.ScriptGenerationOutput
import com.huangguo.drama.domain.NovelFidelityReport
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotTake
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.media.BgmMoodPreset
import com.huangguo.drama.media.EpisodeQaReport
import com.huangguo.drama.data.ProjectModelRoutingConfig
import com.huangguo.drama.media.ExportQualityPreset
import com.huangguo.drama.media.ReframeMode
import com.huangguo.drama.media.FilmColorGrade
import com.huangguo.drama.media.CoverAspectPreset
import com.huangguo.drama.media.PublishPlatformPreset
import com.huangguo.drama.media.SubtitleBurnInConfig
import com.huangguo.drama.media.TransitionDurationPreset
import com.huangguo.drama.media.WatermarkConfig
import com.huangguo.drama.media.WatermarkCorner
import com.huangguo.drama.ui.theme.HuangguoColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class ProjectStudioWave2Actions(
    val onLoadEpisodeReviewNotes: (suspend (episodeId: String) -> List<ShotReviewNote>)? = null,
    val onAddShotReviewNote: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String) -> ShotReviewNote)? = null,
    val onAddShotReviewNoteWithTimestamp: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> ShotReviewNote)? = null,
    val onToggleShotReviewNoteResolved: (suspend (noteId: String, resolved: Boolean) -> ShotReviewNote?)? = null,
    val onDeleteShotReviewNote: (suspend (noteId: String) -> Boolean)? = null,
    val onGenerateCharacterTurnaround: (suspend (projectId: String, characterId: String) -> Result<File>)? = null,
    val onLoadTurnaroundCharacterIds: (suspend (projectId: String) -> Set<String>)? = null,
    val onLoadEpisodeSnapshots: (suspend (episodeId: String) -> List<EpisodeSnapshot>)? = null,
    val onSaveEpisodeSnapshot: (suspend (projectId: String, episodeId: String, label: String) -> Result<EpisodeSnapshot>)? = null,
    val onRestoreEpisodeSnapshot: (suspend (episodeId: String, snapshotId: String) -> Result<List<StoryboardShot>>)? = null,
    val onDeleteEpisodeSnapshot: (suspend (episodeId: String, snapshotId: String) -> Boolean)? = null,
    val onPreviewBatchReplace: (suspend (projectId: String, episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope, ignoreCase: Boolean) -> BatchReplacePreview)? = null,
    val onApplyBatchReplace: (suspend (projectId: String, episodeId: String?, findText: String, replaceText: String, scope: BatchReplaceFieldScope, ignoreCase: Boolean) -> Result<BatchReplacePreview>)? = null,
    val onLoadStyleControls: (suspend (projectId: String) -> ProjectStyleControls)? = null,
    val onUpdateStyleControls: (suspend (projectId: String, moodboardLocalPath: String, moodboardUrl: String, globalSeed: Long?) -> ProjectStyleControls)? = null,
    val onLoadCharacterVoiceSpeeds: (suspend () -> Map<String, Float>)? = null,
    val onUpdateCharacterVoiceSpeed: (suspend (characterId: String, speed: Float) -> Float)? = null,
    val onExtractShotFrameAtMs: (suspend (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Result<File>)? = null,
    val loadFilmPlayback: (suspend (String, Long) -> FilmPlayback?)? = null,
    val captureFilmFrame: (suspend (FilmPlayback, String, Long) -> Result<File>)? = null
)

data class ProjectStudioWave3Actions(
    val continuityStates: List<ContinuityStateUiItem> = emptyList(),
    val continuityWarningsCount: Int = 0,
    val continuityWarningSummary: String = "",
    val onAddContinuityState: (suspend (projectId: String, episodeId: String, category: ContinuityCategoryUi, subject: String, description: String) -> Result<Unit>)? = null,
    val onDeleteContinuityState: (suspend (stateId: String) -> Result<Unit>)? = null,
    val onAutoExtractContinuity: (suspend (projectId: String, episodeId: String) -> Result<Int>)? = null,
    val promptPresets: List<PromptPresetUiItem> = emptyList(),
    val onApplyPresetToShot: (suspend (shotId: String, preset: PromptPresetUiItem) -> Result<StoryboardShot>)? = null,
    val onApplyPresetToEpisode: (suspend (episodeId: String, preset: PromptPresetUiItem) -> Result<Int>)? = null,
    val onSaveCustomPresetFromShot: (suspend (projectId: String, name: String, category: String, promptSnippet: String) -> Result<PromptPresetUiItem>)? = null,
    val onLoadShotTakes: (suspend (shotId: String) -> List<TakeCandidateInfo>)? = null,
    val onSelectFinalTake: (suspend (shotId: String, takeId: String) -> Result<Unit>)? = null,
    val onCleanupObsoleteTakes: (suspend (shotId: String, keepTakeId: String) -> Result<TakeCleanupReport>)? = null,
    val onExportFcpXml: (suspend (episodeId: String) -> Result<File>)? = null,
    val onExportAssSubtitles: (suspend (episodeId: String) -> Result<File>)? = null,
    val onGeneratePublishPack: (suspend (projectId: String, episodeId: String) -> Result<File>)? = null,
    val onExportStoryboardPdf: (suspend (episodeId: String) -> Result<File>)? = null,
    val onAutoCastVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    val characterAnalyticsSummary: String = "",
    // 风格模板（方案 N-2）
    val availableTemplates: List<Pair<String, String>> = emptyList(),
    val onApplyStyleTemplate: (suspend (projectId: String, templateId: String) -> Result<String>)? = null,
    val onExportCurrentTemplate: (suspend (projectId: String, templateName: String) -> Result<File>)? = null,
    // 平台选择发行（方案 Q）
    val selectedPublishPlatform: PublishPlatformPreset = PublishPlatformPreset.BILIBILI_1080P,
    val onSelectPublishPlatform: ((PublishPlatformPreset) -> Unit)? = null,
    // 撤销/重做（方案 S）
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val undoCount: Int = 0,
    val redoCount: Int = 0,
    val nextUndoLabel: String = "",
    val onUndoShotEdit: (suspend (episodeId: String) -> Result<String>)? = null,
    val onRedoShotEdit: (suspend (episodeId: String) -> Result<String>)? = null,
    // 提示词风控与节奏优化（方案 O/P）
    val promptLintSummary: String = "",
    val promptRiskyShotCount: Int = 0,
    val promptHighRiskCount: Int = 0,
    val pacingScore: Int? = null,
    val pacingSummary: String = "",
    val onRunPromptLint: (suspend (episodeId: String) -> Result<String>)? = null,
    val onAutoSanitizePrompts: (suspend (episodeId: String) -> Result<Int>)? = null,
    val onAnalyzePacing: (suspend (episodeId: String) -> Result<String>)? = null,
    val onAutoOptimizePacing: (suspend (episodeId: String) -> Result<Int>)? = null,
    // 方案 X4：重做标签、自定义预设删除与全书 FCPXML 导出
    val nextRedoLabel: String? = null,
    val onDeleteCustomPreset: (suspend (presetId: String) -> Result<Boolean>)? = null,
    val onExportProjectFcpXml: (suspend (projectId: String) -> Result<String>)? = null
)

internal class StudioExportJobTracker {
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

internal data class AssembleFinishingUiState(
    val burnSubtitles: Boolean = true,
    val enableSuspenseEndCard: Boolean = false,
    val enableChapterTitleCard: Boolean = true,
    val selectedColorGrade: FilmColorGrade = FilmColorGrade.NATURAL,
    val selectedQualityPreset: ExportQualityPreset = ExportQualityPreset.CINEMA_1080P,
    val selectedReframeMode: ReframeMode = ReframeMode.CENTER_CROP,
    val watermarkText: String = "",
    val reuseCachedIfUnchanged: Boolean = true,
    val showImportSrtPanel: Boolean = false,
    val importSrtDraft: String = "",
    val showCustomCoverPanel: Boolean = false,
    val showBatchArchiveDialog: Boolean = false,
    val customCoverTitle: String = "",
    val customCoverSubtitle: String = "",
    val customCoverBadge: String = "影视级合集",
    val selectedBgmPreset: BgmMoodPreset? = null,
    val bgmVolume: Float = 0.30f,
    val showFinishingControls: Boolean = false,
    val subtitleBurnInConfig: SubtitleBurnInConfig = SubtitleBurnInConfig(),
    val selectedTransitionPreset: TransitionDurationPreset = TransitionDurationPreset.STANDARD,
    val episodeDefaultTransition: String = "cut",
    val watermarkCorner: WatermarkCorner = WatermarkCorner.BOTTOM_RIGHT,
    val selectedCoverAspect: CoverAspectPreset = CoverAspectPreset.LANDSCAPE_16_9,
    val watermarkOpacity: Float = 0.65f
) {
    fun toPersistableList(): List<Any?> = listOf(
        burnSubtitles,
        enableSuspenseEndCard,
        enableChapterTitleCard,
        selectedColorGrade.name,
        selectedQualityPreset.name,
        selectedReframeMode.name,
        watermarkText,
        reuseCachedIfUnchanged,
        showImportSrtPanel,
        importSrtDraft,
        showCustomCoverPanel,
        showBatchArchiveDialog,
        customCoverTitle,
        customCoverSubtitle,
        customCoverBadge,
        selectedBgmPreset?.name.orEmpty(),
        bgmVolume,
        showFinishingControls,
        subtitleBurnInConfig.fontScale,
        subtitleBurnInConfig.strokeWidthScale,
        subtitleBurnInConfig.respectVerticalSafeArea,
        subtitleBurnInConfig.showSpeakerBadge,
        subtitleBurnInConfig.verticalOffsetNdc,
        selectedTransitionPreset.name,
        episodeDefaultTransition,
        watermarkCorner.name,
        selectedCoverAspect.name,
        watermarkOpacity
    )

    companion object {
        fun defaultFor(
            projectTitle: String,
            projectAspectRatio: String,
            episodeCount: Int,
            episodeBurnSubtitles: Boolean = true
        ): AssembleFinishingUiState = AssembleFinishingUiState(
            burnSubtitles = episodeBurnSubtitles,
            customCoverTitle = projectTitle,
            customCoverSubtitle = "共 ${episodeCount} 章完整合集",
            selectedCoverAspect = CoverAspectPreset.fromRatio(projectAspectRatio)
        )

        fun fromPersistableList(saved: List<Any?>): AssembleFinishingUiState {
            if (saved.size < 27) return AssembleFinishingUiState()
            val colorGradeName = saved[3] as? String
            val qualityName = saved[4] as? String
            val reframeName = saved[5] as? String
            val bgmPresetName = (saved[15] as? String).orEmpty()
            val transitionPresetName = saved[23] as? String
            val watermarkCornerName = saved[25] as? String
            val coverAspectName = saved[26] as? String
            return AssembleFinishingUiState(
                burnSubtitles = saved[0] as? Boolean ?: true,
                enableSuspenseEndCard = saved[1] as? Boolean ?: false,
                enableChapterTitleCard = saved[2] as? Boolean ?: true,
                selectedColorGrade = FilmColorGrade.entries.firstOrNull { it.name == colorGradeName } ?: FilmColorGrade.NATURAL,
                selectedQualityPreset = ExportQualityPreset.entries.firstOrNull { it.name == qualityName } ?: ExportQualityPreset.CINEMA_1080P,
                selectedReframeMode = ReframeMode.entries.firstOrNull { it.name == reframeName } ?: ReframeMode.CENTER_CROP,
                watermarkText = saved[6] as? String ?: "",
                reuseCachedIfUnchanged = saved[7] as? Boolean ?: true,
                showImportSrtPanel = saved[8] as? Boolean ?: false,
                importSrtDraft = saved[9] as? String ?: "",
                showCustomCoverPanel = saved[10] as? Boolean ?: false,
                showBatchArchiveDialog = saved[11] as? Boolean ?: false,
                customCoverTitle = saved[12] as? String ?: "",
                customCoverSubtitle = saved[13] as? String ?: "",
                customCoverBadge = saved[14] as? String ?: "影视级合集",
                selectedBgmPreset = BgmMoodPreset.entries.firstOrNull { it.name == bgmPresetName },
                bgmVolume = (saved[16] as? Float ?: 0.30f).coerceIn(0f, 1f),
                showFinishingControls = saved[17] as? Boolean ?: false,
                subtitleBurnInConfig = SubtitleBurnInConfig(
                    fontScale = saved[18] as? Float ?: 1.0f,
                    strokeWidthScale = saved[19] as? Float ?: 1.0f,
                    respectVerticalSafeArea = saved[20] as? Boolean ?: true,
                    showSpeakerBadge = saved[21] as? Boolean ?: true,
                    verticalOffsetNdc = saved[22] as? Float ?: 0f
                ).normalized(),
                selectedTransitionPreset = TransitionDurationPreset.entries.firstOrNull { it.name == transitionPresetName } ?: TransitionDurationPreset.STANDARD,
                episodeDefaultTransition = saved[24] as? String ?: "cut",
                watermarkCorner = WatermarkCorner.entries.firstOrNull { it.name == watermarkCornerName } ?: WatermarkCorner.BOTTOM_RIGHT,
                watermarkOpacity = (saved.getOrNull(27) as? Float)?.takeIf { it.isFinite() }?.coerceIn(0.1f, 1f) ?: 0.65f,
                selectedCoverAspect = CoverAspectPreset.entries.firstOrNull { it.name == coverAspectName } ?: CoverAspectPreset.LANDSCAPE_16_9
            )
        }
    }
}

internal val AssembleFinishingUiStateSaver: Saver<AssembleFinishingUiState, Any> = listSaver(
    save = { it.toPersistableList() },
    restore = { AssembleFinishingUiState.fromPersistableList(it) }
)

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

@Composable
fun ProjectStudioScreen(
    project: DramaProject,
    characters: List<CharacterAsset>,
    episodes: List<Episode>,
    allShots: List<StoryboardShot>,
    videoConfigs: List<VideoModelConfig>,
    onBack: () -> Unit,
    onGenerateScript: suspend (premise: String, epCount: Int, shotsPerEp: Int) -> ScriptGenerationOutput,
    onSaveCharacter: (CharacterAsset) -> Unit,
    onDeleteCharacter: (String) -> Unit,
    onSaveShot: (StoryboardShot) -> Unit,
    onDeleteShot: (String) -> Unit,
    onGenerateShotVideo: suspend (String) -> Result<StoryboardShot>,
    onBatchGenerateEpisode: suspend (String) -> Pair<Int, Int>,
    onAssembleEpisode: suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, onProgress: (Int) -> Unit) -> Result<String>,
    onPublishToTheater: suspend (episodeId: String) -> Result<Unit>,
    onSpeakDialogue: (String) -> Unit,
    onGoToModelHub: () -> Unit,
    onOpenTheater: () -> Unit,
    scenes: List<SceneAsset> = emptyList(),
    takes: List<ShotTake> = emptyList(),
    onSaveScene: (SceneAsset) -> Unit = {},
    onDeleteScene: (String) -> Unit = {},
    onGenerateKeyframe: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onExtractPrevTailFrame: suspend (shotId: String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException("未配置尾帧提取")) },
    onGenerateShotAudio: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onApplyLipSync: suspend (String) -> Result<StoryboardShot> = { Result.failure(UnsupportedOperationException()) },
    onUploadLocalImage: suspend (File) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onAutoProduceEpisode: suspend (episodeId: String, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary> = { _, _ -> Result.failure(UnsupportedOperationException()) },
    onSelectShotTake: (String, ShotTake) -> Unit = { _, _ -> },
    onEnqueueBackgroundBatch: suspend (String) -> Unit = {},
    onExportJianyingDraft: suspend (String) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    onGenerateCharacterPortrait: suspend (String) -> Result<CharacterAsset> = { Result.failure(UnsupportedOperationException("未配置定妆照服务")) },
    onGenerateSceneConceptArt: suspend (String) -> Result<SceneAsset> = { Result.failure(UnsupportedOperationException("未配置场景生图服务")) },
    onExportEpisodeSrt: suspend (String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置SRT导出")) },
    onAutoProduceEpisodeWithOptions: (suspend (episodeId: String, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<AutoProductionSummary>)? = null,
    onAssembleEpisodeWithBgmVolume: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    onAssembleEpisodeWithOptions: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, filmColorGrade: FilmColorGrade) -> Result<String>)? = null,
    onReorderShot: suspend (episodeId: String, shotId: String, moveUp: Boolean) -> Boolean = { _, _, _ -> false },
    onGenerateBuiltInBgm: suspend (episodeId: String, preset: BgmMoodPreset) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置内置情绪BGM")) },
    onUpdateCharacterOutfitState: suspend (characterId: String, outfitState: String) -> Unit = { _, _ -> },
    onBindCharacterVoiceRef: suspend (characterId: String, audioFile: File) -> Result<CharacterAsset> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹绑定")) },
    onUpdateShotSfxTransition: suspend (shotId: String, sfxCue: String, transitionType: String) -> Unit = { _, _, _ -> },
    onGenerateCoverPoster: suspend (episodeId: String) -> Result<File> = { Result.failure(UnsupportedOperationException("未配置封面海报生成")) },
    onExportJianyingZip: suspend (episodeId: String, bgmFile: File?) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置剪映草稿打包")) },
    onUpdateShotTimeline: suspend (shotId: String, trimStartMs: Long, trimEndMs: Long, audioOffsetMs: Long) -> Unit = { _, _, _, _ -> },
    onUpdateEpisodeSubtitleStyle: suspend (episodeId: String, subtitleStyleId: String) -> Unit = { _, _ -> },
    onUpdateEpisodeBgmPath: suspend (episodeId: String, bgmPath: String) -> Unit = { _, _ -> },
    onLoadEpisodeBgmPath: suspend (episodeId: String) -> String = { "" },
    onGenerateNextEpisode: suspend (projectId: String) -> Result<Episode> = { Result.failure(UnsupportedOperationException("未配置连续剧续写")) },
    onInspectExportedEpisode: suspend (episodeId: String) -> Result<EpisodeQaReport> = { Result.failure(UnsupportedOperationException("未配置成片质检")) },
    onApplyLiveActionPreset: suspend (projectId: String) -> Unit = {},
    onBatchGenerateCharactersAndScenes: suspend (projectId: String) -> Result<Pair<Int, Int>> = { Result.failure(UnsupportedOperationException("未配置批量定妆生图")) },
    onAutoProduceAllEpisodes: suspend (projectId: String, burnSubtitles: Boolean, enableAutoLipSync: Boolean, onProgress: (AutoProductionProgress) -> Unit) -> Result<MultiEpisodeProductionReport> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置全剧多集连产")) },
    onAuditionCharacterVoice: suspend (characterId: String, sampleLine: String) -> Result<File> = { _, _ -> Result.failure(UnsupportedOperationException("未配置声纹试听")) },
    onImportNovelSplitEpisodes: suspend (projectId: String, novelText: String, episodeCount: Int) -> Result<List<Episode>> = { _, _, _ -> Result.failure(UnsupportedOperationException("未配置小说拆集")) },
    onUpdateShotLastFrame: suspend (shotId: String, lastFrameUrl: String) -> Unit = { _, _ -> },
    onEnqueueBackgroundProduction: suspend (episodeId: String) -> String = { "" },
    onEstimateEpisodeCost: (suspend (episodeId: String) -> ProductionCostEstimate)? = null,
    onExportProjectBackup: (suspend (projectId: String) -> Result<ProjectBackupSummary>)? = null,
    onRetryFailedShots: (suspend (episodeId: String) -> Result<Int>)? = null,
    onImportNovelFile: (suspend (projectId: String, file: File) -> Result<String>)? = null,
    onUpdateProjectSettings: ((projectId: String, aspectRatio: String, narratorVoiceId: String, storyBibleNotes: String) -> Unit)? = null,
    onAdaptChapterFaithfully: (suspend (episodeId: String, targetShotCount: Int) -> Result<List<StoryboardShot>>)? = null,
    onExtractStoryBible: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onMergeChaptersToLongFilm: (suspend (projectId: String, episodeIds: List<String>) -> Result<Pair<File, File>>)? = null,
    onCleanupProjectCache: (suspend (projectId: String) -> Result<Long>)? = null,
    onBatchAdaptChaptersFaithfully: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Result<Int>)? = null,
    onBuildLongFilmChapters: (suspend (projectId: String, episodeIds: List<String>) -> Result<String>)? = null,
    onBatchGenerateVisualAssets: (suspend (projectId: String) -> Result<Pair<Int, Int>>)? = null,
    onUpdateEpisodeNovelSource: (suspend (episodeId: String, title: String, sourceNovelText: String) -> Episode?)? = null,
    onBindCharacterRefImage: (suspend (characterId: String, imageFile: File) -> Result<CharacterAsset>)? = null,
    onBindSceneRefImage: (suspend (sceneId: String, imageFile: File) -> Result<SceneAsset>)? = null,
    onInsertStoryboardShot: (suspend (episodeId: String, afterShotNumber: Int?, narration: String, dialogue: String, visualPrompt: String) -> Result<StoryboardShot>)? = null,
    onUpdateShotAssetBindings: (suspend (shotId: String, characterIds: List<String>, sceneId: String) -> StoryboardShot?)? = null,
    onExportStoryboardMarkdown: (suspend (projectId: String, episodeId: String?) -> Result<File>)? = null,
    onExportLongFilmToGallery: (suspend (videoPath: String, displayTitle: String) -> Result<String>)? = null,
    onEnqueueAutoProduceProject: (suspend (projectId: String, episodeIds: List<String>) -> Unit)? = null,
    onPreviewNarratorVoice: ((sampleText: String, voiceId: String) -> Unit)? = null,
    onAssembleEpisodeFull: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    bookRemainingCost: ProductionCostEstimate? = null,
    projectActualCostCny: Double? = null,
    longFormReadinessItems: List<PreflightCheckItem> = emptyList(),
    lockedShotIds: Set<String> = emptySet(),
    onToggleShotLocked: (suspend (shotId: String) -> Boolean)? = null,
    onSplitEpisodeInHalf: (suspend (episodeId: String) -> Result<Pair<Episode, Episode>>)? = null,
    onMergeEpisodeWithNext: (suspend (episodeId: String) -> Result<Episode>)? = null,
    onMergeCharacters: (suspend (projectId: String, sourceCharacterId: String, targetCharacterId: String) -> Result<CharacterAsset>)? = null,
    onAutoAssignCharacterVoices: (suspend (projectId: String) -> Result<Int>)? = null,
    onEnqueueAutoProduceProjectWithBudget: (suspend (projectId: String, episodeIds: List<String>, maxBudgetCny: Double) -> Unit)? = null,
    onExportPortableZip: (suspend (projectId: String) -> Result<File>)? = null,
    initialEpisodeId: String? = null,
    /** 宿主持有的章节选择。独立使用时由界面保存选择。 */
    activeEpisodeId: String? = null,
    onActiveEpisodeChanged: ((episodeId: String) -> Unit)? = null,
    availableDiskSpaceBytes: Long = -1L,
    characterAppearanceIndex: Map<String, Pair<List<Int>, Int>> = emptyMap(),
    unusedProjectAssets: UnusedProjectAssets? = null,
    onCleanupUnusedAssets: (suspend (projectId: String) -> Result<Int>)? = null,
    onDuplicateShot: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onBindLocalShotVideo: (suspend (shotId: String, videoFile: File) -> Result<StoryboardShot>)? = null,
    onApplyPrevShotLastFrame: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    onListShotTakes: ((shotId: String) -> List<ShotTakeRecord>)? = null,
    onRestoreShotTake: (suspend (shotId: String, takePath: String) -> Result<StoryboardShot>)? = null,
    onPreviewCompiledPrompt: (suspend (projectId: String, shotId: String) -> Result<CompiledPromptPreview>)? = null,
    onAnalyzeNovelFidelity: (suspend (episodeId: String) -> Result<NovelFidelityReport>)? = null,
    onUpdateEpisodeStoryMemory: (suspend (episodeId: String, summary: String) -> Result<Episode>)? = null,
    onBatchDeleteEpisodes: (suspend (projectId: String, episodeIds: List<String>) -> Result<Int>)? = null,
    onDeriveSceneVariant: (suspend (projectId: String, sceneId: String, variantLabel: String) -> Result<SceneAsset>)? = null,
    projectGlossary: ProjectGlossaryConfig? = null,
    onSaveProjectGlossary: (suspend (projectId: String, config: ProjectGlossaryConfig) -> Unit)? = null,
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
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap(),
    onImportAudioFirstChapter: suspend (title: String, audioFile: File?, subtitleText: String?, subtitleFormat: String?) -> Result<Episode> = { _, _, _, _ -> Result.failure(UnsupportedOperationException("未配置有声书自动切镜")) },
    onAssembleEpisodeWithCache: (suspend (episodeId: String, burnSubtitles: Boolean, bgmFile: File?, bgmVolume: Float, includeCliffhangerEndCard: Boolean, includeChapterTitleCard: Boolean, filmColorGrade: FilmColorGrade, watermarkText: String, qualityPreset: ExportQualityPreset, reuseCachedIfUnchanged: Boolean, onProgress: (Int) -> Unit) -> Result<String>)? = null,
    wave2Actions: ProjectStudioWave2Actions = ProjectStudioWave2Actions(),
    wave3Actions: ProjectStudioWave3Actions = ProjectStudioWave3Actions(),
    modifier: Modifier = Modifier,
    wave8Actions: StudioWave8Actions = StudioWave8Actions.noop(),
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    jumpToEpisodeAndShot: Pair<String, String>? = null,
    onConsumedJumpTarget: () -> Unit = {},
    onEnqueueBackgroundBatchAdapt: (suspend (projectId: String, episodeIds: List<String>, targetShotCount: Int) -> Unit)? = null,
    onUpdateEpisodeDefaultTransition: (suspend (episodeId: String, transitionType: String) -> Unit)? = null,
    onGenerateCoverPosterWithAspect: (suspend (episodeId: String, preset: CoverAspectPreset) -> Result<File>)? = null,
    onFinishingConfigChanged: ((subtitleBurnInConfig: SubtitleBurnInConfig, transitionDurationPreset: TransitionDurationPreset, watermarkConfig: WatermarkConfig, coverAspectPreset: CoverAspectPreset) -> Unit)? = null,
    onAutoBindMissingCharacters: (() -> Unit)? = null,
    onRepairMissingDialogues: (() -> Unit)? = null,
    onImportStoryboardMarkdown: ((String) -> Unit)? = null,
    onMoveEpisode: ((fromIndex: Int, toIndex: Int) -> Unit)? = null,
    onOpenProducerDashboard: (() -> Unit)? = null,
    jumpToStudioTarget: Triple<Int, String?, String?>? = null,
    onConsumedStudioTarget: () -> Unit = {},
    onCreateShot: (suspend (StoryboardShot) -> Result<StoryboardShot>)? = null,
    onEstimateEpisodeWithOptions: (suspend (String, Boolean) -> ProductionCostEstimate)? = null,
    onEnqueueProductionWithOptions: (suspend (String, Boolean) -> String)? = null,
    autoLipSync: Boolean = false,
    onAutoLipSyncChange: ((Boolean) -> Unit)? = null,
    onSaveEditedShot: (suspend (StoryboardShot, StoryboardShot) -> Result<StoryboardShot>)? = null
) {
    val scope = rememberCoroutineScope()
    var selectedTab by rememberSaveable(project.id) { mutableIntStateOf(2) }
    val tabs = listOf("剧本拆解", "角色场景", "分镜出片", "合成发布")

    var standaloneEpisodeId by rememberSaveable(project.id, initialEpisodeId) {
        val preferred = initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
        mutableStateOf(preferred ?: episodes.firstOrNull()?.id.orEmpty())
    }
    val requestedEpisodeId = activeEpisodeId ?: standaloneEpisodeId
    val selectedEpisodeId = requestedEpisodeId.takeIf { id -> episodes.any { it.id == id } }
        ?: initialEpisodeId?.takeIf { id -> episodes.any { it.id == id } }
        ?: episodes.firstOrNull()?.id.orEmpty()
    LaunchedEffect(activeEpisodeId, selectedEpisodeId) {
        if (activeEpisodeId == null && standaloneEpisodeId != selectedEpisodeId) {
            standaloneEpisodeId = selectedEpisodeId
            onActiveEpisodeChanged?.invoke(selectedEpisodeId)
        }
    }
    val selectEpisode: (String) -> Unit = { epId ->
        if (epId.isNotBlank()) {
            if (activeEpisodeId == null) standaloneEpisodeId = epId
            onActiveEpisodeChanged?.invoke(epId)
        }
    }
    var pendingHighlightShotId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(jumpToEpisodeAndShot) {
        val target = jumpToEpisodeAndShot
        if (target != null && target.first.isNotBlank()) {
            selectEpisode(target.first)
            pendingHighlightShotId = target.second.takeIf { it.isNotBlank() }
            selectedTab = 2
            onConsumedJumpTarget()
        }
    }
    LaunchedEffect(jumpToStudioTarget) {
        val target = jumpToStudioTarget
        if (target != null) {
            val (targetTab, epId, shotId) = target
            selectedTab = targetTab.coerceIn(0, tabs.lastIndex)
            if (!epId.isNullOrBlank()) {
                selectEpisode(epId)
            }
            pendingHighlightShotId = shotId?.takeIf { it.isNotBlank() }
            onConsumedStudioTarget()
        }
    }

    val session = remember(project.id) { ProjectStudioSessionState() }
    val episodeState = remember(project.id, selectedEpisodeId) { ProjectStudioEpisodeState() }
    val currentSelectedEpisode = episodes.firstOrNull { it.id == selectedEpisodeId }
    var assembleFinishingState by rememberSaveable(
        project.id,
        selectedEpisodeId,
        stateSaver = AssembleFinishingUiStateSaver
    ) {
        mutableStateOf(
            AssembleFinishingUiState.defaultFor(
                projectTitle = project.title,
                projectAspectRatio = project.aspectRatio,
                episodeCount = episodes.size,
                episodeBurnSubtitles = currentSelectedEpisode?.burnSubtitles ?: true
            )
        )
    }
    var syncedDefaultCoverSubtitle by remember(project.id, selectedEpisodeId) {
        mutableStateOf("共 ${episodes.size} 章完整合集")
    }
    var syncedEpisodeBurnSubtitles by remember(project.id, selectedEpisodeId) {
        mutableStateOf(currentSelectedEpisode?.burnSubtitles)
    }
    LaunchedEffect(project.id, selectedEpisodeId, episodes.size, currentSelectedEpisode?.burnSubtitles) {
        val targetSubtitle = "共 ${episodes.size} 章完整合集"
        val currentState = assembleFinishingState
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
        val epBurn = currentSelectedEpisode?.burnSubtitles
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
            assembleFinishingState = updated
        }
    }
    BackHandler(enabled = episodeState.preview != null) {
        episodeState.preview = null
    }
    DisposableEffect(session) {
        onDispose {
            runCatching { session.activeVoicePlayer?.release() }
            session.activeVoicePlayer = null
            session.exportJobTracker.clearIfSame(null)
        }
    }

    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeReviewNotes) {
        val loader = wave2Actions.onLoadEpisodeReviewNotes
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeReviewNotes = runCatchingCancellable { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(selectedEpisodeId, wave2Actions.onLoadEpisodeSnapshots) {
        val loader = wave2Actions.onLoadEpisodeSnapshots
        if (selectedEpisodeId.isNotBlank() && loader != null) {
            episodeState.episodeSnapshots = runCatchingCancellable { loader(selectedEpisodeId) }.getOrElse { emptyList() }
        }
    }
    LaunchedEffect(project.id, characters.size, wave2Actions.onLoadTurnaroundCharacterIds) {
        val loader = wave2Actions.onLoadTurnaroundCharacterIds
        if (loader != null) {
            session.turnaroundCharacterIds = runCatchingCancellable { loader(project.id) }.getOrElse { emptySet() }
        }
    }
    LaunchedEffect(project.id, wave2Actions.onLoadStyleControls) {
        val loader = wave2Actions.onLoadStyleControls
        if (loader != null) {
            session.styleControls = runCatchingCancellable { loader(project.id) }.getOrElse { ProjectStyleControls() }
        }
    }
    LaunchedEffect(project.id, characters.size, wave2Actions.onLoadCharacterVoiceSpeeds) {
        val loader = wave2Actions.onLoadCharacterVoiceSpeeds
        if (loader != null) {
            session.characterVoiceSpeeds = runCatchingCancellable { loader() }.getOrElse { emptyMap() }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(HuangguoColors.ObsidianBg)
            .imePadding()
    ) {
        ProjectStudioTopChrome(
            project = project,
            availableDiskSpaceBytes = availableDiskSpaceBytes,
            statusBanner = session.statusBanner,
            tabs = tabs,
            selectedTab = selectedTab,
            projectRoutingConfig = projectRoutingConfig,
            isRoutingCorrupted = isRoutingCorrupted,
            onOpenGlobalSearch = { wave8Actions.onOpenGlobalSearch() },
            onOpenProjectModelRouting = { wave8Actions.onOpenProjectModelRouting(project.id) },
            onOpenProducerDashboard = onOpenProducerDashboard,
            onBack = onBack,
            onGoToModelHub = onGoToModelHub,
            onDismissBanner = { session.statusBanner = null },
            onSelectTab = { selectedTab = it }
        )

        when (selectedTab) {
            0 -> ProjectStudioScriptTabHost(
                project = project,
                episodes = episodes,
                onGenerateScript = onGenerateScript,
                onSpeakDialogue = onSpeakDialogue,
                onGenerateNextEpisode = onGenerateNextEpisode,
                onApplyLiveActionPreset = onApplyLiveActionPreset,
                onImportNovelSplitEpisodes = onImportNovelSplitEpisodes,
                onImportNovelFile = onImportNovelFile,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onAdaptChapterFaithfully = onAdaptChapterFaithfully,
                onBatchAdaptChaptersFaithfully = onBatchAdaptChaptersFaithfully,
                onUpdateEpisodeNovelSource = onUpdateEpisodeNovelSource,
                onEnqueueAutoProduceProject = onEnqueueAutoProduceProject,
                onPreviewNarratorVoice = onPreviewNarratorVoice,
                bookRemainingCost = bookRemainingCost,
                projectActualCostCny = projectActualCostCny,
                longFormReadinessItems = longFormReadinessItems,
                onSplitEpisodeInHalf = onSplitEpisodeInHalf,
                onMergeEpisodeWithNext = onMergeEpisodeWithNext,
                onEnqueueAutoProduceProjectWithBudget = onEnqueueAutoProduceProjectWithBudget,
                onAnalyzeNovelFidelity = onAnalyzeNovelFidelity,
                onUpdateEpisodeStoryMemory = onUpdateEpisodeStoryMemory,
                onBatchDeleteEpisodes = onBatchDeleteEpisodes,
                projectGlossary = projectGlossary,
                onSaveProjectGlossary = onSaveProjectGlossary,
                episodeProgressById = episodeProgressById,
                onImportAudioFirstChapter = onImportAudioFirstChapter,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onSelectTab = { selectedTab = it },
                onEnqueueBackgroundBatchAdapt = onEnqueueBackgroundBatchAdapt?.let { enqueue ->
                    { episodeIds, targetShotCount ->
                        enqueue(project.id, episodeIds, targetShotCount)
                    }
                },
                onAutoBindMissingCharacters = onAutoBindMissingCharacters,
                onRepairMissingDialogues = onRepairMissingDialogues,
                onImportStoryboardMarkdown = onImportStoryboardMarkdown,
                onMoveEpisode = onMoveEpisode
            )
            1 -> ProjectStudioAssetsTabHost(
                project = project,
                characters = characters,
                onSaveCharacter = onSaveCharacter,
                onDeleteCharacter = onDeleteCharacter,
                scenes = scenes,
                onSaveScene = onSaveScene,
                onDeleteScene = onDeleteScene,
                onGenerateCharacterPortrait = onGenerateCharacterPortrait,
                onGenerateSceneConceptArt = onGenerateSceneConceptArt,
                onUpdateCharacterOutfitState = onUpdateCharacterOutfitState,
                onBindCharacterVoiceRef = onBindCharacterVoiceRef,
                onBatchGenerateCharactersAndScenes = onBatchGenerateCharactersAndScenes,
                onAuditionCharacterVoice = onAuditionCharacterVoice,
                onUpdateProjectSettings = onUpdateProjectSettings,
                onExtractStoryBible = onExtractStoryBible,
                onBatchGenerateVisualAssets = onBatchGenerateVisualAssets,
                onBindCharacterRefImage = onBindCharacterRefImage,
                onBindSceneRefImage = onBindSceneRefImage,
                onMergeCharacters = onMergeCharacters,
                onAutoAssignCharacterVoices = onAutoAssignCharacterVoices,
                characterAppearanceIndex = characterAppearanceIndex,
                unusedProjectAssets = unusedProjectAssets,
                onCleanupUnusedAssets = onCleanupUnusedAssets,
                onDeriveSceneVariant = onDeriveSceneVariant,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session
            )
            2 -> ProjectStudioStoryboardTabHost(
                autoLipSync = autoLipSync,
                onAutoLipSyncChange = onAutoLipSyncChange,
                onSaveEditedShot = onSaveEditedShot,
                project = project,
                onCreateShot = onCreateShot,
                projectVideoOverride = projectRoutingConfig.videoProviderId.trim(),
                projectModelOverride = projectRoutingConfig.videoModelName.trim(),
                estimateConfigKey = remember(projectRoutingConfig, bookRemainingCost, lockedShotIds) { Any() },
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                videoConfigs = videoConfigs,
                onSaveShot = onSaveShot,
                onDeleteShot = onDeleteShot,
                onGenerateShotVideo = onGenerateShotVideo,
                onBatchGenerateEpisode = onBatchGenerateEpisode,
                onSpeakDialogue = onSpeakDialogue,
                scenes = scenes,
                takes = takes,
                onGenerateKeyframe = onGenerateKeyframe,
                onExtractPrevTailFrame = onExtractPrevTailFrame,
                onGenerateShotAudio = onGenerateShotAudio,
                onApplyLipSync = onApplyLipSync,
                onUploadLocalImage = onUploadLocalImage,
                onAutoProduceEpisode = onAutoProduceEpisode,
                onSelectShotTake = onSelectShotTake,
                onEnqueueBackgroundBatch = onEnqueueBackgroundBatch,
                onAutoProduceEpisodeWithOptions = onAutoProduceEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onUpdateShotSfxTransition = onUpdateShotSfxTransition,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onAutoProduceAllEpisodes = onAutoProduceAllEpisodes,
                onUpdateShotLastFrame = onUpdateShotLastFrame,
                onEnqueueBackgroundProduction = onEnqueueBackgroundProduction,
                onEstimateEpisodeCost = onEstimateEpisodeCost,
                onEstimateEpisodeWithOptions = onEstimateEpisodeWithOptions,
                onEnqueueProductionWithOptions = onEnqueueProductionWithOptions,
                onRetryFailedShots = onRetryFailedShots,
                onInsertStoryboardShot = onInsertStoryboardShot,
                onUpdateShotAssetBindings = onUpdateShotAssetBindings,
                lockedShotIds = lockedShotIds,
                onToggleShotLocked = onToggleShotLocked,
                onDuplicateShot = onDuplicateShot,
                onBindLocalShotVideo = onBindLocalShotVideo,
                onApplyPrevShotLastFrame = onApplyPrevShotLastFrame,
                onListShotTakes = onListShotTakes,
                onRestoreShotTake = onRestoreShotTake,
                onPreviewCompiledPrompt = onPreviewCompiledPrompt,
                episodeProgressById = episodeProgressById,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                wave8Actions = wave8Actions,
                highlightShotId = pendingHighlightShotId,
                onConsumedHighlightShot = { pendingHighlightShotId = null }
            )
            3 -> ProjectStudioAssembleTabHost(
                project = project,
                characters = characters,
                episodes = episodes,
                allShots = allShots,
                onAssembleEpisode = onAssembleEpisode,
                onPublishToTheater = onPublishToTheater,
                onOpenTheater = onOpenTheater,
                onExportJianyingDraft = onExportJianyingDraft,
                onExportEpisodeSrt = onExportEpisodeSrt,
                onAssembleEpisodeWithBgmVolume = onAssembleEpisodeWithBgmVolume,
                onAssembleEpisodeWithOptions = onAssembleEpisodeWithOptions,
                onReorderShot = onReorderShot,
                onGenerateBuiltInBgm = onGenerateBuiltInBgm,
                onGenerateCoverPoster = onGenerateCoverPoster,
                onExportJianyingZip = onExportJianyingZip,
                onUpdateShotTimeline = onUpdateShotTimeline,
                onUpdateEpisodeSubtitleStyle = onUpdateEpisodeSubtitleStyle,
                onUpdateEpisodeBgmPath = onUpdateEpisodeBgmPath,
                onLoadEpisodeBgmPath = onLoadEpisodeBgmPath,
                onInspectExportedEpisode = onInspectExportedEpisode,
                onExportProjectBackup = onExportProjectBackup,
                onMergeChaptersToLongFilm = onMergeChaptersToLongFilm,
                onCleanupProjectCache = onCleanupProjectCache,
                onBuildLongFilmChapters = onBuildLongFilmChapters,
                onExportStoryboardMarkdown = onExportStoryboardMarkdown,
                onExportLongFilmToGallery = onExportLongFilmToGallery,
                onAssembleEpisodeFull = onAssembleEpisodeFull,
                lockedShotIds = lockedShotIds,
                onExportPortableZip = onExportPortableZip,
                onInspectAudioVideoSync = onInspectAudioVideoSync,
                onCalibrateShotDurations = onCalibrateShotDurations,
                onExportAudiobook = onExportAudiobook,
                onExportWebVtt = onExportWebVtt,
                onImportEditedSrt = onImportEditedSrt,
                onExportStoryboardHtml = onExportStoryboardHtml,
                onExportMultiChapterJianying = onExportMultiChapterJianying,
                onGenerateCustomLongFilmCover = onGenerateCustomLongFilmCover,
                onBuildPublishMetadataKit = onBuildPublishMetadataKit,
                onAssembleEpisodePro = onAssembleEpisodePro,
                onRenderingActiveChanged = onRenderingActiveChanged,
                episodeProgressById = episodeProgressById,
                onAssembleEpisodeWithCache = onAssembleEpisodeWithCache,
                wave2Actions = wave2Actions,
                wave3Actions = wave3Actions,
                scope = scope,
                session = session,
                episodeState = episodeState,
                selectedEpisodeId = selectedEpisodeId,
                selectEpisode = selectEpisode,
                onReframeEpisodeVideo = { targetAspect ->
                    scope.launch {
                        val (w, h) = if (targetAspect == "9:16") 720 to 1280 else 1280 to 720
                        wave8Actions.onReframeEpisodeVideo(selectedEpisodeId, w, h, ReframeMode.CENTER_CROP, 0f)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "${targetAspect} 重构图成片"
                                session.statusBanner = "已生成 ${targetAspect} 重构图成片：${it.name}"
                            }
                            .onFailure { session.statusBanner = "重构图导出失败：${it.message ?: "未知错误"}" }
                    }
                },
                onReframeEpisodeVideoWithMode = { targetAspect, mode ->
                    scope.launch {
                        val (w, h) = if (targetAspect == "9:16") 720 to 1280 else 1280 to 720
                        wave8Actions.onReframeEpisodeVideo(selectedEpisodeId, w, h, mode, 0f)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "${targetAspect} 重构图成片"
                                session.statusBanner = "已生成 ${targetAspect} 重构图成片：${it.name}"
                            }
                            .onFailure { session.statusBanner = "重构图导出失败：${it.message ?: "未知错误"}" }
                    }
                },
                onExportFcpXmlPackageZip = {
                    scope.launch {
                        wave8Actions.onExportFcpXmlZip(selectedEpisodeId)
                            .onSuccess {
                                session.lastWave8ExportFile = it
                                session.lastWave8ExportLabel = "FCPXML 自包含素材包"
                                session.statusBanner = "已导出 FCPXML 自包含素材包：${it.name}"
                            }
                            .onFailure { session.statusBanner = "导出 FCPXML 自包含包失败：${it.message ?: "未知错误"}" }
                    }
                },
                onRenderEpisode = wave8Actions.onRenderEpisode,
                onQueueEpisodeRender = { epId, burnSubtitles, options ->
                    scope.enqueueStudioWork(session) {
                        val workName = wave8Actions.onQueueEpisodeRender?.invoke(epId, burnSubtitles, options)
                            ?: wave8Actions.onEnqueueBackgroundAssemble(epId, burnSubtitles)
                        if (workName.isNotBlank()) "已入队后台单集成片：$workName" else "未配置后台成片队列"
                    }
                },
                onEnqueueBackgroundMergeLongFilm = { selectedIds ->
                    val ids = selectedIds
                    if (ids.isEmpty()) {
                        session.statusBanner = "未勾选任何章节，未入队后台长片合集"
                    } else scope.enqueueStudioWork(session) {
                        val workName = wave8Actions.onEnqueueBackgroundMergeLongFilm(project.id, ids)
                        if (workName.isNotBlank()) {
                            "已入队后台长片合集（${ids.size} 章）：$workName"
                        } else {
                            "未配置后台长片合集队列"
                        }
                    }
                },
                onBatchAssembleAndArchiveEpisodes = { episodeIds ->
                    scope.launch {
                        wave8Actions.onBatchArchiveEpisodes(project.id, episodeIds, "mp4_dir")
                            .onSuccess {
                                if (it.isFile && it.length() > 0L && it.extension == "zip") {
                                    session.lastWave8ExportFile = it
                                    session.lastWave8ExportLabel = "多集批量归档包"
                                    session.statusBanner = "所选 ${episodeIds.size} 集归档完成：${it.absolutePath}"
                                } else session.statusBanner = "归档失败：未生成完整 ZIP"
                            }
                            .onFailure { session.statusBanner = "多集批量归档失败：${it.message ?: "未知错误"}" }
                    }
                },
                onUpdateEpisodeDefaultTransition = onUpdateEpisodeDefaultTransition ?: { epId, transitionType ->
                    allShots
                        .filter { it.episodeId == epId }
                        .forEach { shot ->
                            onUpdateShotSfxTransition(shot.id, shot.sfxCue, transitionType)
                        }
                },
                onGenerateCoverPosterWithAspect = onGenerateCoverPosterWithAspect,
                onFinishingConfigChanged = { burnInConfig, transitionPreset, watermarkConfig, coverAspect ->
                    session.lastFinishingSubtitleConfig = burnInConfig
                    session.lastFinishingTransitionPreset = transitionPreset
                    session.lastFinishingWatermarkConfig = watermarkConfig
                    session.lastFinishingCoverAspect = coverAspect
                    onFinishingConfigChanged?.invoke(
                        burnInConfig,
                        transitionPreset,
                        watermarkConfig,
                        coverAspect
                    )
                },
                finishingState = assembleFinishingState,
                onFinishingStateChange = { assembleFinishingState = it }
            )
        }
    }

    ProjectStudioPreviewOverlay(
        project = project,
        selectedEpisodeId = selectedEpisodeId,
        scope = scope,
        session = session,
        episodeState = episodeState,
        onAddShotReviewNote = wave2Actions.onAddShotReviewNote,
        onAddShotReviewNoteWithTimestamp = wave2Actions.onAddShotReviewNoteWithTimestamp,
        onExtractShotFrameAtMs = wave2Actions.onExtractShotFrameAtMs
    )
}

@Composable
private fun ProjectStudioTopChrome(
    project: DramaProject,
    availableDiskSpaceBytes: Long,
    statusBanner: String?,
    tabs: List<String>,
    selectedTab: Int,
    projectRoutingConfig: ProjectModelRoutingConfig = ProjectModelRoutingConfig(projectId = ""),
    isRoutingCorrupted: Boolean = false,
    onOpenGlobalSearch: () -> Unit = {},
    onOpenProjectModelRouting: () -> Unit = {},
    onOpenProducerDashboard: (() -> Unit)? = null,
    onBack: () -> Unit,
    onGoToModelHub: () -> Unit,
    onDismissBanner: () -> Unit,
    onSelectTab: (Int) -> Unit
) {
    // Top Header
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = HuangguoColors.TextPrimary
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = project.title,
                color = HuangguoColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val defaultBadge = VideoProviderType.entries
                .firstOrNull { it.id == project.defaultProviderId }?.displayName ?: project.defaultProviderId
            Text(
                text = "${project.genre.label} · ${VideoAspectRatio.fromRatio(project.aspectRatio).displayName} · $defaultBadge",
                color = HuangguoColors.TextMuted,
                fontSize = 11.sp,
                maxLines = 1
            )
        }
        if (onOpenProducerDashboard != null) {
            Text(
                text = "制片看板",
                color = HuangguoColors.SkyProcessing,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .padding(end = 6.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(HuangguoColors.SurfaceElevated)
                    .border(1.dp, HuangguoColors.SkyProcessing.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                    .clickable { onOpenProducerDashboard() }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
        Text(
            text = "搜全剧",
            color = HuangguoColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .padding(end = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.SurfaceElevated)
                .border(1.dp, HuangguoColors.BorderSubtle, RoundedCornerShape(10.dp))
                .clickable { onOpenGlobalSearch() }
                .padding(horizontal = 8.dp, vertical = 6.dp)
        )
        ProjectRoutingStatusBadge(
            routingConfig = projectRoutingConfig,
            onClick = onOpenProjectModelRouting,
            modifier = Modifier.padding(end = 6.dp),
            isCorrupted = isRoutingCorrupted
        )
        Text(
            text = "模型设置",
            color = HuangguoColors.MangoGold,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(HuangguoColors.AccentSoftBg)
                .clickable { onGoToModelHub() }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }

    if (availableDiskSpaceBytes in 0L until (500L * 1024L * 1024L)) {
        val availMb = (availableDiskSpaceBytes / (1024L * 1024L)).coerceAtLeast(0L)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.ErrorSoftBg)
                .border(1.dp, HuangguoColors.CrimsonHot.copy(alpha = 0.35f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "存储空间不足预警：剩余仅 ${availMb} MB（低于 500 MB），建议先清理缓存再渲染导出",
                color = HuangguoColors.ErrorInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
        }
    }

    if (!statusBanner.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(HuangguoColors.AccentSoftBg)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = statusBanner.orEmpty(),
                color = HuangguoColors.MangoGold,
                fontSize = 12.sp,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .defaultMinSize(minWidth = 40.dp, minHeight = 40.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "关闭提示横幅",
                        onClick = onDismissBanner
                    )
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "关闭",
                    color = HuangguoColors.TextMuted,
                    fontSize = 11.sp
                )
            }
        }
    }

    TabRow(
        selectedTabIndex = selectedTab,
        containerColor = HuangguoColors.SurfaceDark,
        contentColor = HuangguoColors.MangoGold,
        indicator = { positions ->
            if (selectedTab < positions.size) {
                TabRowDefaults.SecondaryIndicator(
                    modifier = Modifier.tabIndicatorOffset(positions[selectedTab]),
                    color = HuangguoColors.MangoGold
                )
            }
        }
    ) {
        tabs.forEachIndexed { idx, label ->
            Tab(
                selected = selectedTab == idx,
                onClick = { onSelectTab(idx) },
                text = {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (selectedTab == idx) FontWeight.Bold else FontWeight.Normal,
                        color = if (selectedTab == idx) HuangguoColors.MangoGold else HuangguoColors.TextSecondary
                    )
                }
            )
        }
    }
}

@Composable
private fun ProjectStudioPreviewOverlay(
    project: DramaProject,
    selectedEpisodeId: String,
    scope: CoroutineScope,
    session: ProjectStudioSessionState,
    episodeState: ProjectStudioEpisodeState,
    onAddShotReviewNote: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String) -> ShotReviewNote)?,
    onAddShotReviewNoteWithTimestamp: (suspend (projectId: String, episodeId: String, shotId: String, tag: ReviewIssueTag, comment: String, timestampMs: Long) -> ShotReviewNote)? = null,
    onExtractShotFrameAtMs: (suspend (shotId: String, timestampMs: Long, setAsNextShotFirstFrame: Boolean) -> Result<File>)? = null
) {
    episodeState.preview?.let { preview ->
        VideoSequencePreviewDialog(
            preview = preview,
            aspectRatio = project.aspectRatio,
            onAddQuickReviewNote = onAddShotReviewNote?.let { addReviewNote ->
                { shotId, tag, comment ->
                    if (selectedEpisodeId.isNotBlank()) {
                        scope.launch {
                            try {
                                val created = addReviewNote(project.id, selectedEpisodeId, shotId, tag, comment)
                                episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                                session.statusBanner = "已添加审片批注（${tag.label}）"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                            }
                        }
                    }
                }
            },
            reviewNotes = episodeState.episodeReviewNotes,
            onAddQuickReviewNoteWithTimestamp = onAddShotReviewNoteWithTimestamp?.let { addReviewNoteWithTs ->
                { shotId, tag, comment, timestampMs ->
                    if (selectedEpisodeId.isNotBlank()) {
                        scope.launch {
                            try {
                                val created = addReviewNoteWithTs(project.id, selectedEpisodeId, shotId, tag, comment, timestampMs)
                                episodeState.episodeReviewNotes = listOf(created) + episodeState.episodeReviewNotes.filterNot { it.id == created.id }
                                session.statusBanner = "已添加审片批注（${tag.label} · ${timestampMs}ms）"
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                session.statusBanner = "添加批注失败：${e.message ?: "未知错误"}"
                            }
                        }
                    }
                }
            },
            onCaptureCurrentFrameAsNextFirstFrame = onExtractShotFrameAtMs?.let { extractFrame ->
                { shotId, sourceTimestampMs ->
                    scope.launch {
                        try {
                            extractFrame(shotId, sourceTimestampMs, true).fold(
                                onSuccess = { file ->
                                    session.statusBanner = "已截取当前帧设为下一镜首帧：${file.name}"
                                },
                                onFailure = { err ->
                                    session.statusBanner = "截帧设为下一镜首帧失败：${err.message ?: "未知错误"}"
                                }
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            session.statusBanner = "截帧设为下一镜首帧失败：${e.message ?: "未知错误"}"
                        }
                    }
                }
            },
            onDismiss = { episodeState.preview = null }
        )
    }
}

@Composable
internal fun EpisodeQuickNavigatorBar(
    episodes: List<Episode>,
    selectedEpisodeId: String,
    onSelectEpisode: (String) -> Unit,
    onStatusMessage: (String) -> Unit = {},
    episodeProgressById: Map<String, EpisodeShotProgressRow> = emptyMap()
) {
    var searchQuery by remember { mutableStateOf("") }
    val filteredEpisodes = remember(episodes, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            episodes
        } else {
            episodes.filter { ep ->
                ep.title.contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}集".contains(q, ignoreCase = true) ||
                    "第${ep.episodeNumber}章".contains(q, ignoreCase = true) ||
                    ep.episodeNumber.toString() == q
            }
        }
    }
    val firstUnexportedEp = remember(episodes) {
        episodes.firstOrNull { it.exportedVideoPath.isBlank() }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("章节快搜", fontSize = 12.sp, color = HuangguoColors.TextMuted) },
                singleLine = true,
                colors = studioFieldColors(),
                modifier = Modifier.weight(1f)
            )
            ChipButton(
                label = "跳至首个未成片章",
                selected = false,
                enabled = firstUnexportedEp != null
            ) {
                if (firstUnexportedEp != null) {
                    searchQuery = ""
                    onSelectEpisode(firstUnexportedEp.id)
                    onStatusMessage("已定位至首个未成片章：第${firstUnexportedEp.episodeNumber}集 ${firstUnexportedEp.title}")
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filteredEpisodes, key = { it.id }) { ep ->
                val epRow = episodeProgressById[ep.id]
                val epLabel = if (epRow != null && epRow.totalShots > 0) {
                    "第${ep.episodeNumber}集 (${epRow.completedShots}/${epRow.totalShots})"
                } else {
                    "第${ep.episodeNumber}集"
                }
                ChipButton(
                    label = epLabel,
                    selected = ep.id == selectedEpisodeId
                ) { onSelectEpisode(ep.id) }
            }
        }
    }
}

@Composable
internal fun ChipButton(
    label: String,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected && enabled) HuangguoColors.MangoGold else HuangguoColors.SurfaceElevated)
            .semantics { this.selected = selected }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = when {
                !enabled -> HuangguoColors.TextMuted
                selected -> Color.White
                else -> HuangguoColors.TextSecondary
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
internal fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = HuangguoColors.MangoGold,
    unfocusedBorderColor = HuangguoColors.BorderSubtle,
    focusedContainerColor = Color.White,
    unfocusedContainerColor = HuangguoColors.InsetSurface,
    focusedLabelColor = HuangguoColors.MangoGold,
    unfocusedLabelColor = HuangguoColors.TextSecondary,
    focusedTextColor = HuangguoColors.TextPrimary,
    unfocusedTextColor = HuangguoColors.TextPrimary,
    cursorColor = HuangguoColors.MangoGold
)

private val SUPPORTED_BGM_EXTENSIONS = setOf("mp3", "wav", "m4a", "aac", "ogg", "flac")

/**
 * 解析本地配乐的目标扩展名：优先使用文件显示名，其次回退到 MIME 子类型。
 */
internal fun resolveBgmExtension(displayName: String?, mimeType: String?): String {
    val fromName = displayName
        ?.substringAfterLast('.', "")
        ?.trim()
        ?.lowercase(Locale.US)
        ?.takeIf { it in SUPPORTED_BGM_EXTENSIONS }
    if (fromName != null) return fromName

    return when (mimeType?.substringAfter('/', "")?.trim()?.lowercase(Locale.US).orEmpty()) {
        "mpeg", "mp3" -> "mp3"
        "wav", "wave", "x-wav" -> "wav"
        "mp4", "m4a", "x-m4a", "aac" -> "m4a"
        "ogg", "vorbis" -> "ogg"
        "flac", "x-flac" -> "flac"
        else -> "audio"
    }
}

internal fun formatProductionCostCny(costCny: Double): String =
    if (costCny <= 0.0) "免费演练 ¥0.00" else String.format(Locale.US, "¥%.2f", costCny)

internal fun formatEstimatedDuration(seconds: Int): String {
    val safeSec = seconds.coerceAtLeast(0)
    val mins = safeSec / 60
    val remSec = safeSec % 60
    return when {
        mins > 0 && remSec > 0 -> "${mins}分${remSec}秒"
        mins > 0 -> "${mins}分钟"
        else -> "${safeSec}秒"
    }
}
