package com.huangguo.drama.data

import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.comic.ComicExporter
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.io.File

enum class ShotImageMode(val label: String) {
    TEXT_TO_IMAGE("文生图"),
    IMAGE_TO_IMAGE("图生图")
}

/** Lightweight, UI-safe projection of a shot's active image mode and inputs. */
data class ShotImageSummary(
    val mode: ShotImageMode,
    val profileId: String,
    val manualReferenceCount: Int,
    val includeAutomatic: Boolean,
    val hasCustomPrompt: Boolean,
    val customPromptPreview: String = "",
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
    val sfxText: String = "",
    val denoiseStrength: Float? = null,
    val chainPreviousKeyframe: Boolean = false,
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val seed: Long? = null,
    val aspectRatioOverride: String = "",
    val keyframeHistory: List<String> = emptyList(),
    val dominantCharacterId: String = "",
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
    val negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val innerMonologue: String = "",
    val sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
    val primaryBubbleFontScale: Float = 1.0f,
    val primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO,
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val insetFocusPrompt: String = "",
    val secondaryImagePath: String = "",
    val sceneAnchorOverride: String = "",
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = ""
)

/**
 * Null follows the compiler; an explicitly cleared negative prompt stays empty.
 * Image-to-image keeps `prompt`/`negativePrompt` for compatibility with existing manifests.
 * Text-to-image stores independent overrides in `textPrompt`/`textNegativePrompt`.
 */
@Serializable
data class ShotImageSettings(
    val prompt: String? = null,
    val negativePrompt: String? = null,
    val references: List<String> = emptyList(),
    // Keep explicit opt-outs in existing manifests and paid task identities.
    @OptIn(ExperimentalSerializationApi::class)
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val includeAutomatic: Boolean = false,
    // Empty follows the default image slot. Never persist a connection or credentials here.
    val profileId: String = "",
    // Null preserves legacy manifests: infer I2I only when references or automatic refs are enabled.
    val mode: ShotImageMode? = null,
    val textPrompt: String? = null,
    val textNegativePrompt: String? = null,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val bubblePlacement: WebtoonBubblePlacement = WebtoonBubblePlacement.BOTTOM,
    val sfxText: String = "",
    val denoiseStrength: Float? = null,
    val chainPreviousKeyframe: Boolean = false,
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val loraOverrides: List<ShotLoraOverride> = emptyList(),
    val controlNetOverride: ShotControlNetOverride? = null,
    val seed: Long? = null,
    val aspectRatioOverride: String = "",
    val keyframeHistory: List<String> = emptyList(),
    val dominantCharacterId: String = "",
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val characterWardrobeStates: Map<String, WardrobeDishevelment> = emptyMap(),
    val negativePreset: ToptoonNegativePreset = ToptoonNegativePreset.NONE,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val innerMonologue: String = "",
    val sfxStylePreset: WebtoonSfxStylePreset = WebtoonSfxStylePreset.AUTO,
    val sfxRotationOverride: Float? = null,
    val sfxFontScale: Float = 1.0f,
    val primaryBubbleFontScale: Float = 1.0f,
    val primaryBubbleTailDirection: WebtoonBubbleTailDirection = WebtoonBubbleTailDirection.AUTO,
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val triadLayering: TriadSceneLayering = TriadSceneLayering.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val gutterHeightMultiplier: Float = 1.0f,
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val insetFocusPrompt: String = "",
    val secondaryImagePath: String = "",
    val sceneAnchorOverride: String = "",
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = ""
) {
    /**
     * 计算本镜最终生图画幅比例：支持跟随项目、显式指定比例，或按条漫格高节奏自动切换。
     */
    fun effectiveAspectRatio(projectAspectRatio: String): String {
        val raw = aspectRatioOverride.trim()
        return when {
            raw == ASPECT_RATIO_AUTO_BY_RHYTHM -> when (panelRhythm) {
                WebtoonPanelRhythm.COMPACT_BEAT -> "4:3"
                WebtoonPanelRhythm.STANDARD -> projectAspectRatio.ifBlank { "3:4" }
                WebtoonPanelRhythm.LONG_EMOTION -> "9:16"
                WebtoonPanelRhythm.FULL_BLEED_HERO -> "9:16"
            }
            raw.isNotEmpty() -> raw
            else -> projectAspectRatio
        }
    }

    companion object {
        const val ASPECT_RATIO_AUTO_BY_RHYTHM = "AUTO_BY_RHYTHM"
        const val MAX_KEYFRAME_HISTORY = 8

        fun appendKeyframeHistory(
            existingHistory: List<String>,
            previousPath: String
        ): List<String> {
            val clean = previousPath.trim()
            if (clean.isEmpty()) return existingHistory.take(MAX_KEYFRAME_HISTORY)
            return (listOf(clean) + existingHistory.filter { it.isNotBlank() && it != clean })
                .take(MAX_KEYFRAME_HISTORY)
        }
    }
    val effectiveMode: ShotImageMode
        get() = mode ?: if (references.isNotEmpty() || includeAutomatic) {
            ShotImageMode.IMAGE_TO_IMAGE
        } else {
            ShotImageMode.TEXT_TO_IMAGE
        }

    fun activePromptOverride(forMode: ShotImageMode = effectiveMode): String? =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) prompt else textPrompt

    fun activeNegativeOverride(forMode: ShotImageMode = effectiveMode): String? =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) negativePrompt else textNegativePrompt

    fun withPromptOverride(forMode: ShotImageMode, value: String?): ShotImageSettings =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) copy(prompt = value) else copy(textPrompt = value)

    fun withNegativeOverride(forMode: ShotImageMode, value: String?): ShotImageSettings =
        if (forMode == ShotImageMode.IMAGE_TO_IMAGE) copy(negativePrompt = value) else copy(textNegativePrompt = value)

    fun validate(limit: Int) {
        require(prompt == null || prompt.isNotBlank()) { "图生图最终提示词不能为空" }
        require(textPrompt == null || textPrompt.isNotBlank()) { "文生图最终提示词不能为空" }
        require(references.distinct().size == references.size) { "请移除重复参考图" }
        if (effectiveMode == ShotImageMode.IMAGE_TO_IMAGE) {
            require(references.size <= limit) { "本镜有 ${references.size} 张手选图，当前模型上限 $limit 张，请调整后再生成" }
        }
    }

    fun validateStoredReferences(limit: Int) {
        validate(limit)
        if (effectiveMode != ShotImageMode.IMAGE_TO_IMAGE) return
        references.forEachIndexed { index, path ->
            check(ComicExporter.isDecodableImage(File(path))) { "手选参考图 ${index + 1} 缺失或损坏，请移除后重新选择" }
        }
    }

    fun selectReferences(automatic: List<String>, limit: Int): List<String> {
        validate(limit)
        if (effectiveMode == ShotImageMode.TEXT_TO_IMAGE) return emptyList()
        references.forEachIndexed { index, path ->
            check(ComicExporter.isDecodableImage(File(path))) { "手选参考图 ${index + 1} 缺失或损坏，请移除后重新选择" }
        }
        val autoPool = when {
            includeAutomatic -> automatic
            chainPreviousKeyframe -> automatic.take(1)
            else -> emptyList()
        }
        val selected = (references + autoPool).distinct().take(limit)
        check(selected.isNotEmpty()) {
            if (limit <= 0) "当前模型参考图上限为 0，无法图生图；请切换支持参考图的模型或改用文生图"
            else "图生图模式至少需要 1 张参考图，请添加参考图、开启自动补图，或切回文生图"
        }
        return selected
    }
}
