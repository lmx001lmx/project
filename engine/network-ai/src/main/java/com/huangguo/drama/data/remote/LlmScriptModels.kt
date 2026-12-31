package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.domain.DialogueCheck
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelCharacterNameExtractor

import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotDirectionAutoTagger
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.anthropicMessagesEndpoint
import com.huangguo.drama.agent.extractScriptFinishReason
import com.huangguo.drama.agent.extractScriptResponseText
import com.huangguo.drama.agent.geminiGenerateContentEndpoint
import com.huangguo.drama.agent.inferLlmProviderKind
import com.huangguo.drama.agent.putOpenAiGenerationOptions
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.toScriptProtocolBody
import kotlinx.serialization.json.JsonObjectBuilder
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import java.util.UUID
import java.util.logging.Logger
import kotlin.math.round
import kotlin.random.Random

object FlexibleIntSerializer : KSerializer<Int> {
    private val NUMBER_TOKEN_REGEX = Regex("-?\\d+(?:\\.\\d+)?")

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.huangguo.drama.data.remote.FlexibleInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) {
        encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonPrimitive) {
                element.intOrNull?.let { return it }
                element.doubleOrNull?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
                val raw = element.content.trim()
                raw.toIntOrNull()?.let { return it }
                raw.toDoubleOrNull()?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
                NUMBER_TOKEN_REGEX.find(raw)?.value?.toDoubleOrNull()?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
            }
            return 0
        }
        return decoder.decodeInt()
    }
}

object FlexibleFloatSerializer : KSerializer<Float> {
    private val NUMBER_TOKEN_REGEX = Regex("-?\\d+(?:\\.\\d+)?")

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.huangguo.drama.data.remote.FlexibleFloat", PrimitiveKind.FLOAT)

    override fun serialize(encoder: Encoder, value: Float) {
        encoder.encodeFloat(value)
    }

    override fun deserialize(decoder: Decoder): Float {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonPrimitive) {
                element.doubleOrNull?.takeIf { it.isFinite() }?.let { return it.toFloat() }
                val raw = element.content.trim()
                raw.toFloatOrNull()?.takeIf { it.isFinite() }?.let { return it }
                NUMBER_TOKEN_REGEX.find(raw)?.value?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { return it }
            }
            return 1.0f
        }
        return decoder.decodeFloat()
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedCharacterItem(
    val name: String,
    @JsonNames("role_tag") val roleTag: String = "配角",
    @JsonNames("appearance_prompt") val appearancePrompt: String = "",
    @JsonNames("wardrobe_prompt") val wardrobePrompt: String = "",
    val aliases: List<String> = emptyList(),
    @JsonNames("role_tier") val roleTier: String = ""
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedSceneItem(
    val name: String,
    @JsonNames("environment_prompt") val environmentPrompt: String = "",
    @JsonNames("lighting_style") val lightingStyle: String = "场景光影"
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedStoryboardBundle(
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    val episodes: List<GeneratedEpisodeItem> = emptyList(),
    @JsonNames("story_memory_summary") val storyMemorySummary: String = ""
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedEpisodeItem(
    @JsonNames("episode_number")
    @Serializable(with = FlexibleIntSerializer::class)
    val episodeNumber: Int = 0,
    val title: String = "",
    val synopsis: String = "",
    @JsonNames("hook_ending") val hookEnding: String = "",
    @JsonNames("story_memory_summary") val storyMemorySummary: String = "",
    val shots: List<GeneratedShotItem> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedExtraBubbleItem(
    @JsonNames("character_name", "name") val speaker: String = "",
    @JsonNames("content", "line") val text: String = "",
    @JsonNames("bubble_style") val style: String = ""
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class GeneratedShotItem(
    val scale: String = "MS",
    @JsonNames("character_name") val characterName: String = "",
    @JsonNames("scene_name") val sceneName: String = "",
    @JsonNames("visual_prompt") val visualPrompt: String = "",
    val dialogue: String = "",
    val narration: String = "",
    @JsonNames("emotion_mood") val emotionMood: String = "沉静叙事",
    @JsonNames("source_ids") val sourceIds: List<String> = emptyList(),
    @JsonNames("omit_narration") val omitNarration: Boolean = false,
    @JsonNames("extra_bubbles") val extraBubbles: List<GeneratedExtraBubbleItem> = emptyList(),
    @JsonNames("camera_angle") val cameraAngle: String = "",
    @JsonNames("shot_angle") val shotAngle: String = "",
    @JsonNames("panel_rhythm") val panelRhythm: String = "",
    @JsonNames("two_shot_staging") val twoShotStaging: String = "",
    @JsonNames("wardrobe_state") val wardrobeState: String = "",
    @JsonNames("character_wardrobe_states") val characterWardrobeStates: Map<String, String> = emptyMap(),
    @JsonNames("bubble_style") val bubbleStyle: String = "",
    @JsonNames("sfx_text") val sfxText: String = "",
    @JsonNames("inner_monologue") val innerMonologue: String = "",
    @JsonNames("pov_mode") val povMode: String = "",
    @JsonNames("micro_expression") val microExpression: String = "",
    @JsonNames("detail_insert_focus") val detailInsertFocus: String = "",
    @JsonNames("triad_layering") val triadLayering: String = "",
    @JsonNames("lighting_preset") val lightingPreset: String = "",
    @JsonNames("dominant_character_id", "dominant_character", "dominantCharacter") val dominantCharacterId: String = "",
    @JsonNames("spatial_anchor") val spatialAnchor: String = "",
    @JsonNames("height_contrast") val heightContrast: String = "",
    @JsonNames("gutter_transition") val gutterTransition: String = "",
    @JsonNames("gutter_height_multiplier")
    @Serializable(with = FlexibleFloatSerializer::class)
    val gutterHeightMultiplier: Float = 1.0f,
    @JsonNames("composite_layout") val compositeLayout: String = "",
    @JsonNames("inset_focus_prompt") val insetFocusPrompt: String = "",
    @JsonNames("action_beat") val actionBeat: String = "",
    @JsonNames("eye_line") val eyeLine: String = "",
    @JsonNames("pose_template_tag") val poseTemplateTag: String = ""
)

data class ScriptGenerationOutput(
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val usedRemoteLlm: Boolean,
    val note: String,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList(),
    val shotExtraBubblesByShotId: Map<String, List<WebtoonExtraBubble>> = emptyMap(),
    val shotDirectionHintsByShotId: Map<String, ShotImageSettings> = emptyMap()
)

data class GeneratedScriptResult(
    val episode: Episode,
    val shots: List<StoryboardShot>,
    val storyMemorySummary: String,
    val usedRemoteLlm: Boolean,
    val note: String,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList(),
    val continuityDeltaJson: String? = null,
    val shotExtraBubblesByShotId: Map<String, List<WebtoonExtraBubble>> = emptyMap(),
    val shotDirectionHintsByShotId: Map<String, ShotImageSettings> = emptyMap()
)

typealias GeneratedScriptBundle = GeneratedScriptResult

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SplitNovelEpisodeItem(
    @JsonNames("episode_number")
    @Serializable(with = FlexibleIntSerializer::class)
    val episodeNumber: Int = 0,
    @JsonNames("episode_title") val episodeTitle: String = "",
    val title: String = "",
    @JsonNames("episode_synopsis") val episodeSynopsis: String = "",
    val synopsis: String = "",
    @JsonNames("hook_ending") val hookEnding: String = "",
    @JsonNames("story_memory_summary") val storyMemorySummary: String = "",
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    val shots: List<GeneratedShotItem> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SplitNovelBundle(
    val episodes: List<SplitNovelEpisodeItem> = emptyList(),
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    @JsonNames("story_memory_summary") val storyMemorySummary: String = ""
)

@Serializable
data class FidelityDialoguePatch(
    val action: String,
    val targetShotId: String,
    val dialogue: String = "",
    val visualPrompt: String = "",
    val narration: String = "",
    val characterIds: List<String> = emptyList(),
    val sourceStart: Int? = null,
    val episodeId: String? = null
)

@Serializable
internal data class FidelityDialoguePatchEnvelope(
    val patches: List<FidelityDialoguePatch> = emptyList()
)

