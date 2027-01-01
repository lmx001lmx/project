package com.huangguo.drama.ui.workbench

import com.huangguo.drama.data.ChapterOpeningContinuityChoice
import com.huangguo.drama.data.CompiledPromptPreview
import com.huangguo.drama.data.EpisodeContinuityV2Bundle
import com.huangguo.drama.data.ProofreadDialogueLine
import com.huangguo.drama.data.ShotImageMode
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotImageSummary
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonBubblePlacement
import com.huangguo.drama.data.WebtoonPoseTemplate
import com.huangguo.drama.data.ProjectWebtoonScriptState
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.WebtoonRelationshipCard
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.data.local.ShotImageModel
import com.huangguo.drama.domain.model.ArcBaselineCheckpoint
import com.huangguo.drama.domain.model.CharacterContinuityProfile
import com.huangguo.drama.domain.model.ForeshadowingEntry
import com.huangguo.drama.domain.model.SceneSpatialAnchor
import com.huangguo.drama.domain.model.ShotContinuityOverride
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset

data class ContinuityV2UiActions(
    val revision: Int = 0,
    val loadEpisodeBundle: suspend (projectId: String, episodeId: String) -> Result<EpisodeContinuityV2Bundle>,
    val onApplyOverride: suspend (ShotContinuityOverride) -> Result<Unit>,
    val onRemoveOverride: suspend (projectId: String, overrideId: String) -> Result<Unit>,
    val onApplyOpeningChoice: suspend (projectId: String, episodeId: String, ChapterOpeningContinuityChoice) -> Result<String>,
    val onSolidifyBaseline: suspend (projectId: String, episodeId: String, String) -> Result<ArcBaselineCheckpoint>,
    val loadForeshadowings: (suspend (projectId: String) -> Result<List<ForeshadowingEntry>>)? = null,
    val onSaveForeshadowing: (suspend (projectId: String, ForeshadowingEntry) -> Result<List<ForeshadowingEntry>>)? = null,
    val onProofreadDialogue: (suspend (projectId: String, episodeId: String) -> Result<List<ProofreadDialogueLine>>)? = null,
    val loadSceneSpatialAnchors: (suspend (projectId: String) -> Result<List<SceneSpatialAnchor>>)? = null,
    val onSaveSceneSpatialAnchor: (suspend (projectId: String, SceneSpatialAnchor) -> Result<List<SceneSpatialAnchor>>)? = null,
    val loadCharacterProfiles: (suspend (projectId: String) -> Result<List<CharacterContinuityProfile>>)? = null,
    val onSaveCharacterProfile: (suspend (projectId: String, CharacterContinuityProfile) -> Result<List<CharacterContinuityProfile>>)? = null
)

data class ShotModelActions(
    val models: List<ShotImageModel>,
    val load: suspend (StoryboardShot) -> Result<String>,
    val select: suspend (StoryboardShot, String) -> Result<String>,
    val openModelHub: () -> Unit,
    val selectChapter: suspend (episodeId: String, ids: Set<String>, locked: Set<String>, profileId: String, preserveAgnes: Boolean) -> Result<String>,
    val chapterRevision: Int = 0,
    val loadSummary: (suspend (StoryboardShot) -> Result<ShotImageSummary>)? = null,
    val selectMode: (suspend (StoryboardShot, ShotImageMode) -> Result<String>)? = null,
    val selectChapterMode: (suspend (episodeId: String, ids: Set<String>, locked: Set<String>, mode: ShotImageMode) -> Result<String>)? = null,
    val loadChapterModes: (suspend (episodeId: String) -> Result<Map<String, ShotImageMode>>)? = null,
    val selectDirection: (suspend (StoryboardShot, ShotCameraAngle, WebtoonPanelRhythm, WebtoonLightingPreset, TwoShotStaging, WardrobeDishevelment, WebtoonBubbleStyle) -> Result<String>)? = null,
    val selectChapterLighting: (suspend (episodeId: String, ids: Set<String>, locked: Set<String>, preset: WebtoonLightingPreset) -> Result<String>)? = null,
    val loadChapterDirections: (suspend (episodeId: String) -> Result<Map<String, ShotImageSettings>>)? = null,
    val autoOptimizeRhythm: (suspend (episodeId: String, ids: Set<String>, locked: Set<String>) -> Result<String>)? = null
)

typealias SetChapterImagePrompt = suspend (
    episodeId: String, ids: Set<String>, locked: Set<String>, prompt: String?,
    source: CompiledPromptPreview?, targetMode: ShotImageMode
) -> Result<Int>

data class StudioWave8Actions(
    val onSplitShot: suspend (shotId: String) -> Result<Pair<StoryboardShot, StoryboardShot>> = NOOP_SPLIT_SHOT,
    val onMergeWithNextShot: suspend (firstShotId: String, secondShotId: String) -> Result<StoryboardShot> = NOOP_MERGE_WITH_NEXT_SHOT,
    val onMoveShot: suspend (episodeId: String, shotId: String, targetIndex: Int) -> Result<Unit> = NOOP_MOVE_SHOT,
    val onBatchLockShots: suspend (shotIds: Collection<String>, locked: Boolean) -> Result<Int> = NOOP_BATCH_LOCK_SHOTS,
    val onBatchDeleteShots: suspend (episodeId: String, shotIds: Collection<String>) -> Result<Int> = NOOP_BATCH_DELETE_SHOTS,
    val onOpenGlobalSearch: () -> Unit = NOOP_OPEN_GLOBAL_SEARCH,
    val onOpenSingleShotRewrite: (shotId: String) -> Unit = NOOP_OPEN_SINGLE_SHOT_REWRITE,
    val onOpenProjectModelRouting: (projectId: String) -> Unit = NOOP_OPEN_PROJECT_MODEL_ROUTING,
    val onSetChapterLocked: (suspend (episodeId: String, expectedIds: Set<String>, locked: Boolean) -> Result<Int>)? = null,
    val onSaveShotImage: (suspend (CompiledPromptPreview, ShotImageSettings) -> Result<Unit>)? = null,
    val shotModels: ShotModelActions? = null,
    val onSetChapterImagePrompt: SetChapterImagePrompt? = null,
    val continuityV2: ContinuityV2UiActions? = null,
    val onRepairShotRegion: (suspend (shotId: String, instruction: String, denoiseStrength: Float?, maskLocalPath: String?, wardrobeEdit: WardrobeDishevelment?) -> Result<StoryboardShot>)? = null,
    val onRestoreKeyframeVersion: (suspend (shotId: String, historyPath: String) -> Result<StoryboardShot>)? = null,
    val onGenerateShotCandidates: (suspend (shotId: String, count: Int) -> Result<Int>)? = null,
    val onRefineShotFace: (suspend (shotId: String) -> Result<StoryboardShot>)? = null,
    val onQuickUpdateWebtoonPreview: (suspend (shot: StoryboardShot, rhythm: WebtoonPanelRhythm?, placement: WebtoonBubblePlacement?) -> Result<String>)? = null,
    val onBatchApplySceneDirection: (suspend (episodeId: String, shotIds: Collection<String>, copyFromShotId: String?, lightingPreset: WebtoonLightingPreset?, aspectRatioOverride: String?, chainPreviousKeyframe: Boolean?, applyWardrobeProgression: Boolean) -> Result<String>)? = null,
    val onBatchApplySceneDirectionWithUndress: (suspend (episodeId: String, shotIds: Collection<String>, copyFromShotId: String?, lightingPreset: WebtoonLightingPreset?, aspectRatioOverride: String?, chainPreviousKeyframe: Boolean?, applyWardrobeProgression: Boolean, includeUndressing: Boolean) -> Result<String>)? = null,
    val onLoadPoseTemplates: (suspend () -> Result<List<WebtoonPoseTemplate>>)? = null,
    val onSavePoseTemplate: (suspend (shotId: String, name: String, categoryTag: String) -> Result<WebtoonPoseTemplate>)? = null,
    val onApplyPoseTemplate: (suspend (shotId: String, templateId: String) -> Result<String>)? = null,
    val onApplyPoseTemplateWithPreprocessor: (suspend (shotId: String, templateId: String, preprocessor: com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor) -> Result<String>)? = null,
    val onApplyPoseTemplateWithOptions: (suspend (shotId: String, templateId: String, preprocessor: com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor, poseImageOnly: Boolean) -> Result<String>)? = null,
    val onRenamePoseTemplate: (suspend (templateId: String, newName: String, newCategoryTag: String) -> Result<WebtoonPoseTemplate>)? = null,
    val onDeletePoseTemplate: (suspend (templateId: String) -> Result<Unit>)? = null,
    val onBatchRefineShotFaces: (suspend (shotIds: Collection<String>) -> Result<Pair<Int, Int>>)? = null,
    val onInsertEmotionBeatAfter: (suspend (afterShotId: String) -> Result<StoryboardShot>)? = null,
    val onExpandShotToSlowMotion: (suspend (shotId: String, beatCount: Int) -> Result<Int>)? = null,
    val onLoadWebtoonScriptState: (suspend (projectId: String) -> Result<ProjectWebtoonScriptState>)? = null,
    val onUpdateTensionArcPreset: (suspend (projectId: String, WebtoonTensionArcPreset) -> Result<ProjectWebtoonScriptState>)? = null,
    val onUpdateAutoLockRelationships: (suspend (projectId: String, Boolean) -> Result<ProjectWebtoonScriptState>)? = null,
    val onUpsertRelationshipCard: (suspend (projectId: String, WebtoonRelationshipCard) -> Result<List<WebtoonRelationshipCard>>)? = null,
    val onDeleteRelationshipCard: (suspend (projectId: String, cardId: String) -> Result<List<WebtoonRelationshipCard>>)? = null,
    val onAcceptRelationshipProposal: (suspend (projectId: String, proposalId: String) -> Result<ProjectWebtoonScriptState>)? = null,
    val onDismissRelationshipProposal: (suspend (projectId: String, proposalId: String) -> Result<ProjectWebtoonScriptState>)? = null,
    val onRefineShotByPreset: (suspend (shotId: String, preset: WebtoonRepairSemanticPreset, maskLocalPath: String?) -> Result<StoryboardShot>)? = null,
    val onApplySilentBreathingTrim: (suspend (episodeId: String, candidateShotIds: Collection<String>) -> Result<Int>)? = null,
) {

    /**
     * 诊断辅助：检查当前动作包是否挂载了至少一个非默认（非 noop）的自定义业务回调。
     */
    fun hasAnyCustomHandler(): Boolean =
        onRepairShotRegion != null || onRestoreKeyframeVersion != null || onGenerateShotCandidates != null || onRefineShotFace != null || onQuickUpdateWebtoonPreview != null || onBatchApplySceneDirection != null || onBatchApplySceneDirectionWithUndress != null || onApplyPoseTemplate != null || onBatchRefineShotFaces != null || onInsertEmotionBeatAfter != null || onExpandShotToSlowMotion != null || onAcceptRelationshipProposal != null || onDismissRelationshipProposal != null || onRefineShotByPreset != null || onApplySilentBreathingTrim != null || continuityV2 != null || onSetChapterImagePrompt != null || shotModels != null || onSaveShotImage != null || onSetChapterLocked != null ||
            onSplitShot !== NOOP_SPLIT_SHOT ||
            onMergeWithNextShot !== NOOP_MERGE_WITH_NEXT_SHOT ||
            onMoveShot !== NOOP_MOVE_SHOT ||
            onBatchLockShots !== NOOP_BATCH_LOCK_SHOTS ||
            onBatchDeleteShots !== NOOP_BATCH_DELETE_SHOTS ||
            onOpenGlobalSearch !== NOOP_OPEN_GLOBAL_SEARCH ||
            onOpenSingleShotRewrite !== NOOP_OPEN_SINGLE_SHOT_REWRITE ||
            onOpenProjectModelRouting !== NOOP_OPEN_PROJECT_MODEL_ROUTING

    companion object {
        private val NOOP_SPLIT_SHOT: suspend (String) -> Result<Pair<StoryboardShot, StoryboardShot>> = {
            Result.failure(UnsupportedOperationException("未配置拆分分镜回调"))
        }

        private val NOOP_MERGE_WITH_NEXT_SHOT: suspend (String, String) -> Result<StoryboardShot> = { _, _ ->
            Result.failure(UnsupportedOperationException("未配置合并相邻分镜回调"))
        }

        private val NOOP_MOVE_SHOT: suspend (String, String, Int) -> Result<Unit> = { _, _, _ ->
            Result.failure(UnsupportedOperationException("未配置分镜重排回调"))
        }

        private val NOOP_BATCH_LOCK_SHOTS: suspend (Collection<String>, Boolean) -> Result<Int> = { _, _ ->
            Result.success(0)
        }

        private val NOOP_BATCH_DELETE_SHOTS: suspend (String, Collection<String>) -> Result<Int> = { _, _ ->
            Result.success(0)
        }

        private val NOOP_OPEN_GLOBAL_SEARCH: () -> Unit = {}

        private val NOOP_OPEN_SINGLE_SHOT_REWRITE: (String) -> Unit = {}

        private val NOOP_OPEN_PROJECT_MODEL_ROUTING: (String) -> Unit = {}

        private val NOOP_INSTANCE = StudioWave8Actions()

        /**
         * 返回全默认空实现实例，便于预览、单测或未接线场景安全占位。
         */
        fun noop(): StudioWave8Actions = NOOP_INSTANCE
    }
}
