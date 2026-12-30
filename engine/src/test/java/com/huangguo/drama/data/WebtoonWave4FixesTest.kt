package com.huangguo.drama.data

import com.huangguo.drama.agent.NovelAgentComicTools
import com.huangguo.drama.data.remote.ComfyUiPromptRequest
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.data.remote.ShotRewriteContext
import com.huangguo.drama.data.remote.ShotRewritePreset
import com.huangguo.drama.data.remote.SingleShotAiRewriter
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonWave4FixesTest {

    @Test
    fun singleShotRewritePrompt_preservesFullV2DirectorContext() {
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 3,
            visualPrompt = "走廊暖灯下两人对视",
            dialogue = "别走。"
        )
        val ctx = ShotRewriteContext(
            projectTitle = "夜色越界",
            episodeTitle = "第 3 话",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            actionBeat = WebtoonActionBeat.CONTACT,
            eyeLine = WebtoonEyeLine.LOOKING_UP,
            poseTemplateTag = "壁咚压迫",
            compositeLayout = WebtoonCompositeLayout.INSET_BOTTOM_RIGHT,
            gutterTransition = WebtoonGutterTransition.FADE_TO_DARK,
            tensionArcGuidance = "慢热拉扯：先停顿再触碰"
        )

        val prompt = SingleShotAiRewriter.buildRewritePrompt(ctx, ShotRewritePreset.TOPTOON_TENSION)
        assertTrue(prompt.contains("V2 导演锁定约束"))
        assertTrue(prompt.contains(WebtoonActionBeat.CONTACT.label))
        assertTrue(prompt.contains(WebtoonEyeLine.LOOKING_UP.label))
        assertTrue(prompt.contains("壁咚压迫"))
        assertTrue(prompt.contains(WebtoonCompositeLayout.INSET_BOTTOM_RIGHT.label))
        assertTrue(prompt.contains(WebtoonGutterTransition.FADE_TO_DARK.label))
        assertTrue(prompt.contains("慢热拉扯"))
    }

    @Test
    fun dialogueProofreader_detectsHonorificDriftAndAddressRegression() {
        val ep = Episode(id = "e1", projectId = "p1", episodeNumber = 1, title = "试探", synopsis = "")
        val male = CharacterAsset("c1", "p1", "沈砚", "男主", "", "")
        val female = CharacterAsset("c2", "p1", "林知夏", "女主", "", "")
        val shots = listOf(
            StoryboardShot("s1", "e1", "p1", 1, characterIds = listOf("c1", "c2"), visualPrompt = "走廊", dialogue = "林知夏：您确定要这么做吗？"),
            StoryboardShot("s2", "e1", "p1", 2, characterIds = listOf("c1", "c2"), visualPrompt = "逼近", dialogue = "林知夏：阿砚，你手怎么这么凉。"),
            StoryboardShot("s3", "e1", "p1", 3, characterIds = listOf("c1", "c2"), visualPrompt = "抽身", dialogue = "林知夏：沈总，请先放开我。")
        )

        val lines = DialogueProofreader.proofreadChapter(
            episode = ep,
            shots = shots,
            characters = listOf(male, female),
            characterProfiles = emptyMap(),
            resolvedByShotIndex = emptyMap()
        )
        val issueKinds = lines.flatMap { it.issues }.map { it.kind }.toSet()
        assertTrue("应检测到您->你敬语漂移: $issueKinds", "HONORIFIC_DRIFT" in issueKinds)
        assertTrue("应检测到阿砚->沈总称谓回退: $issueKinds", "ADDRESS_REGRESSION" in issueKinds)
    }

    @Test
    fun comfyWorkflowBuilder_supports16And64DimensionAlignment() {
        assertEquals(8, ComfyUiWorkflowBuilder.sanitizeDimensionAlignment(4))
        assertEquals(16, ComfyUiWorkflowBuilder.sanitizeDimensionAlignment(16))
        assertEquals(64, ComfyUiWorkflowBuilder.sanitizeDimensionAlignment(64))

        val (w64, h64) = ComfyUiWorkflowBuilder.parseAlignedDimensions("800x1200", alignTo = 64)
        assertEquals(0, w64 % 64)
        assertEquals(0, h64 % 64)

        val (hw64, hh64) = ComfyUiWorkflowBuilder.computeProportionalHiresDimensions(832, 1216, 2.0f, alignTo = 64)
        assertEquals(0, hw64 % 64)
        assertEquals(0, hh64 % 64)

        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(checkpointName = "flux1-dev.safetensors", dimensionAlignment = 16),
                modelName = "flux1-dev.safetensors",
                positivePrompt = "1boy, 1girl, night window",
                negativePrompt = "low quality",
                size = "777x1033"
            )
        )
        val latentInputs = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .firstOrNull { (it["class_type"] as? JsonPrimitive)?.content == "EmptyLatentImage" }
            ?.get("inputs") as JsonObject
        val lw = (latentInputs["width"] as JsonPrimitive).intOrNull ?: -1
        val lh = (latentInputs["height"] as JsonPrimitive).intOrNull ?: -1
        assertEquals(0, lw % 16)
        assertEquals(0, lh % 16)
    }

    @Test
    fun agentComicTools_exposesTwelveTools_andExposesDirectorAndRepairActions() {
        assertEquals(12, NovelAgentComicTools.TOOL_NAMES.size)
        val spec = NovelAgentComicTools.toolSpecs()
            .first { it.name == NovelAgentComicTools.TOOL_EDIT_COMIC_STRUCTURE }
        assertTrue(spec.parametersSchemaJson.contains("update_panel_director"))
        assertTrue(spec.parametersSchemaJson.contains("prepare_panel_repair"))
        assertTrue(spec.parametersSchemaJson.contains("gutter_transition"))
        assertTrue(spec.parametersSchemaJson.contains("composite_layout"))
        assertTrue(spec.parametersSchemaJson.contains("action_beat"))
        assertTrue(spec.parametersSchemaJson.contains("eye_line"))
        assertTrue(spec.parametersSchemaJson.contains("pose_template_tag"))
        assertTrue(spec.parametersSchemaJson.contains("repair_preset"))
    }
}
