package com.huangguo.drama.data

import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewriteProposal
import com.huangguo.drama.data.remote.SlowMotionBeatItem
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition

/**
 * ShotImageSettings 与单镜 AI 改写 / 慢动作扩镜模型之间的单一真源双向映射器。
 * 收口此前分散在 DramaRepositoryWave8Extensions 与 Wave8MainActivityBridge 的 11~16 字段手工拼装，
 * 并补齐原调用链遗漏的 cameraAngle 与 lightingPreset。
 */
object ShotSettingsMapper {

    fun toRewriteContext(
        projectTitle: String,
        episodeTitle: String,
        previousShot: StoryboardShot?,
        currentShot: StoryboardShot,
        nextShot: StoryboardShot?,
        settings: ShotImageSettings?,
        characterNotes: String = "",
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
        visualStyle: String = "",
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        sceneAnchorHint: String = "",
        tensionArcGuidance: String = ""
    ): ShotRewriteContext = ShotRewriteContext(
        projectTitle = projectTitle,
        episodeTitle = episodeTitle,
        previousShot = previousShot,
        currentShot = currentShot,
        nextShot = nextShot,
        characterNotes = characterNotes,
        aspectRatio = aspectRatio,
        visualStyle = visualStyle,
        relationshipContext = relationshipContext,
        characterVoiceContext = characterVoiceContext,
        sceneAnchorHint = sceneAnchorHint,
        actionBeat = settings?.actionBeat ?: WebtoonActionBeat.NONE,
        eyeLine = settings?.eyeLine ?: WebtoonEyeLine.NONE,
        poseTemplateTag = settings?.poseTemplateTag.orEmpty(),
        compositeLayout = settings?.compositeLayout ?: WebtoonCompositeLayout.NONE,
        gutterTransition = settings?.gutterTransition ?: WebtoonGutterTransition.DEFAULT,
        tensionArcGuidance = tensionArcGuidance,
        microExpression = settings?.microExpression ?: WebtoonMicroExpression.NONE,
        detailInsertFocus = settings?.detailInsertFocus ?: DetailInsertFocus.NONE,
        spatialAnchor = settings?.spatialAnchor ?: TwoShotSpatialAnchor.AUTO,
        heightContrast = settings?.heightContrast ?: TwoShotHeightContrast.AUTO,
        wardrobeState = settings?.wardrobeState ?: WardrobeDishevelment.NEAT,
        povMode = settings?.povMode ?: ShotPovMode.NONE,
        cameraAngle = settings?.cameraAngle ?: ShotCameraAngle.EYE_LEVEL,
        lightingPreset = settings?.lightingPreset ?: WebtoonLightingPreset.AUTO
    )

    fun mergeContext(
        base: ShotImageSettings,
        context: ShotRewriteContext
    ): ShotImageSettings = base.copy(
        actionBeat = context.actionBeat,
        eyeLine = context.eyeLine,
        poseTemplateTag = context.poseTemplateTag,
        compositeLayout = context.compositeLayout,
        gutterTransition = context.gutterTransition,
        microExpression = context.microExpression,
        detailInsertFocus = context.detailInsertFocus,
        spatialAnchor = context.spatialAnchor,
        heightContrast = context.heightContrast,
        wardrobeState = context.wardrobeState,
        povMode = context.povMode,
        cameraAngle = context.cameraAngle,
        lightingPreset = context.lightingPreset
    )

    fun mergeProposal(
        base: ShotImageSettings,
        proposal: ShotRewriteProposal?,
        innerMonologue: String? = null,
        sfxText: String? = null,
        extraBubbles: List<WebtoonExtraBubble>? = null
    ): ShotImageSettings = base.copy(
        innerMonologue = innerMonologue?.trim()?.takeIf { it.isNotEmpty() } ?: base.innerMonologue,
        sfxText = sfxText?.trim()?.takeIf { it.isNotEmpty() } ?: base.sfxText,
        extraBubbles = extraBubbles?.filter { it.text.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: base.extraBubbles,
        microExpression = proposal?.microExpression ?: base.microExpression,
        detailInsertFocus = proposal?.detailInsertFocus ?: base.detailInsertFocus,
        spatialAnchor = proposal?.spatialAnchor ?: base.spatialAnchor,
        heightContrast = proposal?.heightContrast ?: base.heightContrast,
        wardrobeState = proposal?.wardrobeState ?: base.wardrobeState,
        povMode = proposal?.povMode ?: base.povMode,
        actionBeat = proposal?.actionBeat ?: base.actionBeat,
        eyeLine = proposal?.eyeLine ?: base.eyeLine,
        poseTemplateTag = proposal?.poseTemplateTag ?: base.poseTemplateTag,
        compositeLayout = proposal?.compositeLayout ?: base.compositeLayout,
        gutterTransition = proposal?.gutterTransition ?: base.gutterTransition,
        cameraAngle = proposal?.cameraAngle ?: base.cameraAngle,
        lightingPreset = proposal?.lightingPreset ?: base.lightingPreset
    )

    fun toRewriteProposal(
        settings: ShotImageSettings,
        visualPrompt: String,
        dialogue: String,
        rationale: String = "",
        narration: String = ""
    ): ShotRewriteProposal = ShotRewriteProposal(
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        rationale = rationale,
        narration = narration,
        innerMonologue = settings.innerMonologue,
        sfxText = settings.sfxText,
        extraBubbles = settings.extraBubbles,
        microExpression = settings.microExpression,
        detailInsertFocus = settings.detailInsertFocus,
        spatialAnchor = settings.spatialAnchor,
        heightContrast = settings.heightContrast,
        wardrobeState = settings.wardrobeState,
        povMode = settings.povMode,
        actionBeat = settings.actionBeat,
        eyeLine = settings.eyeLine,
        poseTemplateTag = settings.poseTemplateTag,
        compositeLayout = settings.compositeLayout,
        gutterTransition = settings.gutterTransition,
        cameraAngle = settings.cameraAngle,
        lightingPreset = settings.lightingPreset
    )

    fun mergeSlowMotionBeat(
        base: ShotImageSettings,
        beat: SlowMotionBeatItem,
        beatIndex: Int,
        defaultChainedDenoise: Float = 0.55f
    ): ShotImageSettings = base.copy(
        cameraAngle = beat.cameraAngle,
        panelRhythm = beat.panelRhythm,
        twoShotStaging = if (beat.twoShotStaging != TwoShotStaging.NONE) beat.twoShotStaging else base.twoShotStaging,
        wardrobeState = beat.wardrobeState,
        bubbleStyle = beat.bubbleStyle,
        sfxText = beat.sfxText.trim(),
        innerMonologue = beat.innerMonologue.trim(),
        povMode = beat.povMode,
        microExpression = beat.microExpression,
        detailInsertFocus = beat.detailInsertFocus,
        spatialAnchor = beat.spatialAnchor,
        heightContrast = beat.heightContrast,
        actionBeat = beat.actionBeat,
        eyeLine = beat.eyeLine,
        poseTemplateTag = beat.poseTemplateTag.ifBlank { base.poseTemplateTag },
        compositeLayout = beat.compositeLayout,
        gutterTransition = beat.gutterTransition,
        chainPreviousKeyframe = if (beatIndex > 0) true else base.chainPreviousKeyframe,
        denoiseStrength = if (beatIndex > 0) (base.denoiseStrength ?: defaultChainedDenoise) else base.denoiseStrength,
        keyframeHistory = if (beatIndex == 0) base.keyframeHistory else emptyList()
    )

    fun toSlowMotionBeat(
        settings: ShotImageSettings,
        scale: ShotScale = ShotScale.CU,
        visualPrompt: String = "",
        dialogue: String = "",
        narration: String = "",
        emotionMood: String = ""
    ): SlowMotionBeatItem = SlowMotionBeatItem(
        scale = scale,
        visualPrompt = visualPrompt,
        dialogue = dialogue,
        narration = narration,
        innerMonologue = settings.innerMonologue,
        emotionMood = emotionMood,
        cameraAngle = settings.cameraAngle,
        panelRhythm = settings.panelRhythm,
        twoShotStaging = settings.twoShotStaging,
        wardrobeState = settings.wardrobeState,
        bubbleStyle = settings.bubbleStyle,
        sfxText = settings.sfxText,
        povMode = settings.povMode,
        microExpression = settings.microExpression,
        detailInsertFocus = settings.detailInsertFocus,
        spatialAnchor = settings.spatialAnchor,
        heightContrast = settings.heightContrast,
        actionBeat = settings.actionBeat,
        eyeLine = settings.eyeLine,
        poseTemplateTag = settings.poseTemplateTag,
        compositeLayout = settings.compositeLayout,
        gutterTransition = settings.gutterTransition
    )
}
