package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBibleState
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicReferenceKind
import com.huangguo.drama.comic.ComicRegionMaskCompositor
import com.huangguo.drama.comic.referencesFor
import java.io.File
import com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler
import com.huangguo.drama.data.remote.ComfyUiPromptRequest
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiIpAdapterConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.NormalizedMaskBox
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonRepairSemanticPreset
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonDeepPipelineFixesTest {

    @Test
    fun danbooruCompiler_translatesHairEyesPropsAndScenes_andKeepsRefBindingsOutOfClip() {
        val (pos, _) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = "银发红瞳的高挑男人站在雨夜落地窗前，手里端着红酒杯，桌上放着离婚协议。第1张图用于角色「沈砚」",
            cleanNegative = "低质量"
        )
        assertTrue(pos.contains("silver hair"))
        assertTrue(pos.contains("red eyes"))
        assertTrue(pos.contains("tall"))
        assertTrue(pos.contains("wine glass"))
        assertTrue(pos.contains("contract paper") || pos.contains("document"))
        assertTrue(pos.contains("rain on window") || pos.contains("floor-to-ceiling window"))
        assertFalse("CLIP 正向词不应包含中文参考图说明: $pos", pos.contains("第1张图用于"))

        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(checkpointName = "sdxl.safetensors"),
                modelName = "sdxl.safetensors",
                positivePrompt = pos,
                negativePrompt = "low quality",
                size = "768x1024",
                referenceBindingsMeta = "第1张图用于角色「沈砚」"
            )
        )
        val graphStr = compiled.promptGraph.toString()
        assertEquals(1, graphStr.split("第1张图用于角色「沈砚」").size - 1)
        val posNode = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .first { (it["class_type"] as? JsonPrimitive)?.content == "CLIPTextEncode" &&
                (it["_meta"] as? JsonObject)?.containsKey("reference_bindings") == true }
        val clipText = ((posNode["inputs"] as JsonObject)["text"] as JsonPrimitive).content
        assertFalse("CLIPTextEncode inputs.text 不得混入中文参考图说明", clipText.contains("第1张图用于"))
    }

    @Test
    fun maskedIpa_excludesRegionalCharactersFromGlobalIdentityBatch() {
        val cfg = ComfyUiConfig(
            checkpointName = "sdxl.safetensors",
            ipAdapter = ComfyUiIpAdapterConfig(enabled = true, splitStyleAndIdentity = true, maxImages = 4)
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = cfg.checkpointName,
                positivePrompt = "1boy, 1girl",
                negativePrompt = "low quality",
                size = "768x1024",
                ipAdapterStyleImageNames = listOf("style.png"),
                ipAdapterIdentityImageNames = listOf("charA.png", "charB.png"),
                regionalSubjectAPrompt = "silver hair, black suit",
                regionalSubjectBPrompt = "black hair, red dress",
                regionalCharacterAIpImageName = "charA.png",
                regionalCharacterBIpImageName = "charB.png",
                forceRegionalMode = ComfyUiRegionalMode.LEFT_RIGHT
            )
        )
        assertTrue(compiled.appliedFeatures.contains("MaskedIPA(2)"))
        // Global unmasked IPAdapterAdvanced must NOT exist for charA/charB (only style + 2 masked = 3 total)
        val ipaNodes = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .filter { (it["class_type"] as? JsonPrimitive)?.content == "IPAdapterAdvanced" }
        assertEquals(3, ipaNodes.size)
        val unmaskedIpa = ipaNodes.filterNot { (it["inputs"] as JsonObject).containsKey("attn_mask") }
        assertEquals(1, unmaskedIpa.size)
    }

    @Test
    fun comicVisualReferences_breaksPreviousPanelByWardrobeEnumWithoutKeywords() {
        val minimalPng = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
        )
        val tempImg = File.createTempFile("prev_panel_", ".png").apply { writeBytes(minimalPng) }
        try {
            val prev = ComicPanel(
                id = "p0", panelIndex = 0, visualPrompt = "走廊对话", sceneName = "卧室",
                imagePath = tempImg.absolutePath, status = ComicPanelStatus.READY,
                director = ComicDirectorSnapshot(wardrobeState = "NEAT")
            )
            val neatNext = ComicPanel(
                id = "p1_neat", panelIndex = 1, visualPrompt = "近距凝视", sceneName = "卧室",
                director = ComicDirectorSnapshot(wardrobeState = "NEAT")
            )
            val undressNext = ComicPanel(
                id = "p1_undress", panelIndex = 1, visualPrompt = "近距凝视", sceneName = "卧室",
                director = ComicDirectorSnapshot(wardrobeState = "INNERWEAR_HALF_OFF")
            )
            val bible = ComicBibleState(projectId = "p", usePreviousPanel = true)
            val neatChapter = ComicChapter(id = "ch1", projectId = "p", chapterNumber = 1, title = "t", panels = listOf(prev, neatNext))
            assertTrue(bible.referencesFor(neatChapter, neatNext).bindings.any { it.kind == ComicReferenceKind.PREVIOUS })

            val undressChapter = ComicChapter(id = "ch2", projectId = "p", chapterNumber = 1, title = "t", panels = listOf(prev, undressNext))
            assertTrue(bible.referencesFor(undressChapter, undressNext).bindings.none { it.kind == ComicReferenceKind.PREVIOUS })
        } finally {
            tempImg.delete()
        }
    }

    @Test
    fun regionalTags_doNotFallbackToRawChinese_andDynamicRepairBoxFollowsFace() {
        val (tags, dropped) = ComfyDanbooruTagCompiler.compileRegionalTags(
            "waiNSFWIllustrious_v140.safetensors",
            "无法识别的生僻古风虚构词甲乙丙"
        )
        assertEquals("", tags)
        assertTrue(dropped)

        val rightFace = NormalizedMaskBox(0.55f, 0.25f, 0.85f, 0.55f)
        val faceBox = WebtoonRepairSemanticPreset.FACE_EYES.resolveBoxAroundFace(rightFace)
        assertTrue("修复框应随偏右人脸右移: $faceBox", (faceBox.left + faceBox.right) * 0.5f > 0.6f)
        val blended = ComicRegionMaskCompositor.blendArgbWithAlpha(
            orig = 0xFF000000.toInt(),
            edited = 0xFFFFFFFF.toInt(),
            alpha = 0.5f
        )
        val midR = (blended ushr 16) and 0xFF
        assertTrue("羽化混合应产生中间灰度而非硬切边: $midR", midR in 120..136)

        // Upper-right warm-skin cluster -> dynamic face box shifts right
        val skinMap = FloatArray(24 * 24)
        for (y in 2..8) for (x in 15..20) skinMap[y * 24 + x] = 0.9f
        val detected = com.huangguo.drama.comic.ComicBubblePlacement.detectUpperSkinClusterBox(skinMap)
        assertTrue("应检出偏右肤色簇: $detected", detected != null && (detected.left + detected.right) * 0.5f > 0.6f)
    }

    @Test
    fun undressedShot_switchesIpAdapterToLowLeakageOrFaceIdMode() {
        val cfg = ComfyUiConfig(
            checkpointName = "sdxl.safetensors",
            ipAdapter = ComfyUiIpAdapterConfig(enabled = true, splitStyleAndIdentity = true, maxImages = 4, preset = "PLUS (high strength)")
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = cfg.checkpointName,
                positivePrompt = "1girl, partially undressed",
                negativePrompt = "fully clothed",
                size = "768x1024",
                ipAdapterIdentityImageNames = listOf("charA.png"),
                wardrobeState = "INNERWEAR_HALF_OFF"
            )
        )
        val idNode = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .first { (it["class_type"] as? JsonPrimitive)?.content == "IPAdapterAdvanced" }
        val inputs = idNode["inputs"] as JsonObject
        assertEquals("ease in-out", (inputs["weight_type"] as JsonPrimitive).content)
        assertEquals(0.72, (inputs["end_at"] as JsonPrimitive).content.toDouble(), 0.01)

        val faceIdCfg = cfg.copy(ipAdapter = cfg.ipAdapter.copy(preset = "FACEID PLUS V2"))
        val faceIdCompiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = faceIdCfg,
                modelName = faceIdCfg.checkpointName,
                positivePrompt = "1girl, partially undressed",
                negativePrompt = "fully clothed",
                size = "768x1024",
                ipAdapterIdentityImageNames = listOf("charA.png"),
                wardrobeState = "FULLY_UNDRESSED_DRAPED"
            )
        )
        val fidNode = faceIdCompiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .first { (it["class_type"] as? JsonPrimitive)?.content == "IPAdapterAdvanced" }
        val fidInputs = fidNode["inputs"] as JsonObject
        assertEquals("linear", (fidInputs["weight_type"] as JsonPrimitive).content)
        assertEquals(0.85, (fidInputs["end_at"] as JsonPrimitive).content.toDouble(), 0.01)
    }

    @Test
    fun dialogueProofreader_carriesHonorificsAndPhysicalTracesAcrossEpisodes() {
        val male = CharacterAsset("c1", "p1", "沈砚", "男主", "", "")
        val female = CharacterAsset("c2", "p1", "林知夏", "女主", "", "")
        val ep1Shots = listOf(
            StoryboardShot("s1", "e1", "p1", 1, characterIds = listOf("c1", "c2"), visualPrompt = "湿发与锁骨红痕", dialogue = "林知夏：阿砚，你手好凉。")
        )
        val carryover = DialogueProofreader.extractEpisodeCarryover(ep1Shots, listOf(male, female))
        assertTrue(carryover.physicalTraces.contains("湿发"))
        assertTrue(carryover.physicalTraces.contains("红痕"))
        assertEquals("你", carryover.honorificByPair["c2->c1"])
        assertTrue("c2->c1" in carryover.intimatePairs)

        val ep2 = Episode("e2", "p1", 2, "续", "")
        val ep2Shots = listOf(
            StoryboardShot("s2", "e2", "p1", 1, characterIds = listOf("c1", "c2"), visualPrompt = "室内对话", dialogue = "林知夏：沈总，您请自重。")
        )
        val lines = DialogueProofreader.proofreadChapter(
            episode = ep2,
            shots = ep2Shots,
            characters = listOf(male, female),
            characterProfiles = emptyMap(),
            resolvedByShotIndex = emptyMap(),
            priorCarryover = carryover
        )
        val kinds = lines.flatMap { it.issues }.map { it.kind }.toSet()
        assertTrue("跨话应检出敬语漂移: $kinds", "HONORIFIC_DRIFT" in kinds)
        assertTrue("跨话应检出称谓回退: $kinds", "ADDRESS_REGRESSION" in kinds)
        assertTrue("跨话应检出物理痕迹丢失: $kinds", "PHYSICAL_TRACE_LOST" in kinds)
    }
}
