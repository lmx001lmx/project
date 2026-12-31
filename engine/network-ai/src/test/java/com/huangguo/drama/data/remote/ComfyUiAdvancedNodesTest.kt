package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiDetailerConfig
import com.huangguo.drama.domain.model.ComfyUiIpAdapterConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.ComfyUiSecondaryControlNetConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfyUiAdvancedNodesTest {

    @Test
    fun multiControlNet_chainsPrimaryLineartAndSecondaryDepth() {
        val cfg = ComfyUiConfig(
            controlNet = ComfyUiControlNetConfig(
                enabled = true,
                modelName = "controlnet-lineart-sdxl.safetensors",
                preprocessor = ComfyUiControlNetPreprocessor.LINEART_ANIME,
                strength = 0.7f
            ),
            secondaryControlNet = ComfyUiSecondaryControlNetConfig(
                enabled = true,
                modelName = "controlnet-depth-sdxl.safetensors",
                preprocessor = ComfyUiControlNetPreprocessor.DEPTH,
                strength = 0.55f
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "waiIllustrious.safetensors",
                positivePrompt = "2people, embrace",
                negativePrompt = "lowres",
                size = "896x1152",
                controlNetImageName = "ref_pose.png"
            )
        )
        assertTrue(compiled.appliedFeatures.any { it.startsWith("ControlNet(AnimeLineArtPreprocessor)") })
        assertTrue(compiled.appliedFeatures.any { it.startsWith("ControlNet2(DepthAnythingV2Preprocessor)") })
        val applyNodes = compiled.promptGraph.values.count {
            it.jsonObject["class_type"]?.jsonPrimitive?.content == "ControlNetApplyAdvanced"
        }
        assertEquals(2, applyNodes)
    }

    @Test
    fun regionalPromptingAndMaskedIpAdapter_isolateTwoCharactersWithFeatherMasks() {
        val cfg = ComfyUiConfig(
            ipAdapter = ComfyUiIpAdapterConfig(enabled = true, maxImages = 4),
            regional = ComfyUiRegionalConfig(
                mode = ComfyUiRegionalMode.LEFT_RIGHT,
                splitRatio = 0.5f,
                featherPx = 64,
                bindPerCharacterIpAdapter = true,
                perCharacterIpWeight = 0.75f
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "waiIllustrious.safetensors",
                positivePrompt = "2people, dim bedroom",
                negativePrompt = "lowres",
                size = "896x1152",
                ipAdapterIdentityImageNames = listOf("scene.png"),
                regionalSubjectAPrompt = "1boy, black hair, suit",
                regionalSubjectBPrompt = "1girl, brown wavy hair, blushing",
                regionalCharacterAIpImageName = "char_a.png",
                regionalCharacterBIpImageName = "char_b.png"
            )
        )
        assertTrue(compiled.appliedFeatures.contains("Regional(LEFT_RIGHT)"))
        assertTrue(compiled.appliedFeatures.contains("MaskedIPA(2)"))

        val classTypes = compiled.promptGraph.values.map {
            it.jsonObject["class_type"]?.jsonPrimitive?.content.orEmpty()
        }
        assertTrue(classTypes.contains("ConditioningSetMask"))
        assertTrue(classTypes.contains("ConditioningCombine"))
        assertTrue(classTypes.contains("FeatherMask"))
        val maskedIpaCount = compiled.promptGraph.values.count { el ->
            val obj = el.jsonObject
            obj["class_type"]?.jsonPrimitive?.content == "IPAdapterAdvanced" &&
                obj["inputs"]?.jsonObject?.containsKey("attn_mask") == true
        }
        assertEquals(2, maskedIpaCount)
    }

    @Test
    fun detailer_chainsFaceDetailerAndHandDetailerBeforeSaveImage() {
        val cfg = ComfyUiConfig(
            detailer = ComfyUiDetailerConfig(
                enabled = true,
                faceEnabled = true,
                faceDetectorModel = "bbox/face_yolov8m.pt",
                handEnabled = true,
                handDetectorModel = "bbox/hand_yolov8n.pt"
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = "waiIllustrious.safetensors",
                positivePrompt = "portrait, glossy eyes, hands",
                negativePrompt = "bad hands",
                size = "896x1152"
            )
        )
        assertTrue(compiled.appliedFeatures.contains("FaceDetailer"))
        assertTrue(compiled.appliedFeatures.contains("HandDetailer"))
        val detectors = compiled.promptGraph.values.mapNotNull { el ->
            val obj = el.jsonObject
            if (obj["class_type"]?.jsonPrimitive?.content == "UltralyticsDetectorProvider") {
                obj["inputs"]?.jsonObject?.get("model_name")?.jsonPrimitive?.content
            } else null
        }.toSet()
        assertEquals(setOf("bbox/face_yolov8m.pt", "bbox/hand_yolov8n.pt"), detectors)
    }

    @Test
    fun legacyComfyUiConfigJson_deserializesWithNewAdvancedFieldsDefaulted() {
        val old = Json { ignoreUnknownKeys = false }.decodeFromString<ComfyUiConfig>("""{"steps":20}""")
        assertEquals(ComfyUiRegionalMode.OFF, old.regional.mode)
        assertEquals(false, old.detailer.enabled)
        assertEquals(false, old.secondaryControlNet.enabled)
    }
}
