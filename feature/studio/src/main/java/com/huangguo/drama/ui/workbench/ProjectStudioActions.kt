package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.BatchReplaceFieldScope
import com.huangguo.drama.data.BatchReplacePreview
import com.huangguo.drama.data.EpisodeSnapshot
import com.huangguo.drama.data.FilmPlayback
import com.huangguo.drama.data.ProjectStyleControls
import com.huangguo.drama.data.ReviewIssueTag
import com.huangguo.drama.data.ShotReviewNote
import com.huangguo.drama.data.TakeCandidateInfo
import com.huangguo.drama.data.TakeCleanupReport
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.media.PublishPlatformPreset
import java.io.File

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
