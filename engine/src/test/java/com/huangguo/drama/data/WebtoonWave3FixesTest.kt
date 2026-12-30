package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.data.remote.ComfyUiPromptRequest
import com.huangguo.drama.data.remote.ComfyUiWorkflowBuilder
import com.huangguo.drama.domain.model.ComfyUiConfig
import com.huangguo.drama.domain.model.ComfyUiControlNetPreprocessor
import com.huangguo.drama.domain.model.ComfyUiRegionalConfig
import com.huangguo.drama.domain.model.ComfyUiRegionalMode
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonWave3FixesTest {

    @Test
    fun workflowBuilder_injectsClipSetLastLayer_andCompilesRegionalPromptsWithOverlap() {
        val cfg = ComfyUiConfig(
            checkpointName = "waiNSFWIllustrious_v140.safetensors",
            clipSkip = 0, // auto -> -2
            regional = ComfyUiRegionalConfig(
                mode = ComfyUiRegionalMode.LEFT_RIGHT,
                overlapRatio = 0.10f,
                featherPx = 48,
                condStrength = 0.80f,
                setCondArea = "default"
            )
        )
        val compiled = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = cfg,
                modelName = cfg.checkpointName,
                positivePrompt = "dim hallway",
                negativePrompt = "low quality",
                size = "768x1344",
                seed = 42L,
                regionalSubjectAPrompt = "壁咚，冷眸",
                regionalSubjectBPrompt = "咬唇，耳尖发红"
            )
        )
        assertTrue(compiled.appliedFeatures.contains("ClipSkip(-2)"))
        val clipSkipNode = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .firstOrNull { (it["class_type"] as? JsonPrimitive)?.contentOrNull == "CLIPSetLastLayer" }
        assertTrue(clipSkipNode != null)
        val stopLayer = ((clipSkipNode!!["inputs"] as JsonObject)["stop_at_clip_layer"] as JsonPrimitive).intOrNull
        assertEquals(-2, stopLayer)

        val setMaskNodes = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .filter { (it["class_type"] as? JsonPrimitive)?.contentOrNull == "ConditioningSetMask" }
        assertEquals(2, setMaskNodes.size)
        val inputsA = setMaskNodes[0]["inputs"] as JsonObject
        assertEquals(0.80, (inputsA["strength"] as JsonPrimitive).doubleOrNull ?: 0.0, 0.01)
        assertEquals("default", (inputsA["set_cond_area"] as JsonPrimitive).contentOrNull)

        // Regional prompt texts should be compiled to English Danbooru tags, not raw Chinese
        val regionalTexts = compiled.promptGraph.values
            .filterIsInstance<JsonObject>()
            .filter { (it["class_type"] as? JsonPrimitive)?.contentOrNull == "CLIPTextEncode" }
            .map { ((it["inputs"] as JsonObject)["text"] as JsonPrimitive).contentOrNull.orEmpty() }
        assertTrue(regionalTexts.any { it.contains("kabedon") })
        assertTrue(regionalTexts.any { it.contains("biting own lip") })
        assertFalse(regionalTexts.any { it.contains("咬唇，耳尖发红") })

        // Explicit clipSkip = 1 disables CLIPSetLastLayer
        val noSkip = ComfyUiWorkflowBuilder.compile(
            ComfyUiPromptRequest(
                config = ComfyUiConfig(checkpointName = cfg.checkpointName, clipSkip = 1),
                modelName = cfg.checkpointName,
                positivePrompt = "simple",
                negativePrompt = "",
                size = "768x1344",
                seed = 7L
            )
        )
        assertFalse(noSkip.appliedFeatures.any { it.startsWith("ClipSkip") })
    }

    @Test
    fun comicScriptAdapter_parsesV2Fields_andGentlyTruncatesOver120Panels() {
        val panelsJson = (1..122).joinToString(",") { i ->
            """
            {
              "aspect": "TALL_9_16",
              "camera_angle": "中景",
              "visual_prompt": "画面$i",
              "composite_layout": "${if (i == 1) "INSET_BOTTOM_RIGHT" else "NONE"}",
              "inset_focus_prompt": "特写咬唇",
              "action_beat": "CONTACT",
              "eye_line": "LOOKING_LEFT",
              "pose_template_tag": "壁咚",
              "bubbles": []
            }
            """.trimIndent()
        }
        val raw = """{"chapter_title":"长章","panels":[$panelsJson]}"""
        val ch = ComicScriptAdapter.parseComicChapterFromLlmJson(raw, "p1", "c1", "长章")
        assertEquals(120, ch.panels.size)
        val first = ch.panels.first()
        assertEquals(WebtoonCompositeLayout.INSET_BOTTOM_RIGHT, first.compositeLayout)
        assertEquals("特写咬唇", first.insetFocusPrompt)
        assertEquals(WebtoonActionBeat.CONTACT, first.actionBeat)
        assertEquals(WebtoonEyeLine.LOOKING_LEFT, first.eyeLine)
        assertEquals("壁咚", first.poseTemplateTag)
    }

    @Test
    fun sync_dedupsExtraBubblesBySpeakerAndText_andCopiesDirectorStyle() {
        val panel = ComicPanel(id = "pan1", panelIndex = 0, visualPrompt = "主图")
        val shot = StoryboardShot("s1", "e1", "p1", 1, visualPrompt = "主图", dialogue = "嗯")
        val report = ComicShotReport("e1", listOf(shot), emptyMap())
        val synced = report.applyToComic(
            panel = panel,
            shot = shot,
            field = SyncField.DIRECTOR_STYLE,
            extraBubbles = emptyList(),
            insetFocusPrompt = "特写手腕指印",
            actionBeat = WebtoonActionBeat.PEAK,
            eyeLine = WebtoonEyeLine.EYE_CONTACT_LOCKED,
            poseTemplateTag = "俯身压制"
        )
        assertEquals("特写手腕指印", synced.insetFocusPrompt)
        assertEquals(WebtoonActionBeat.PEAK, synced.actionBeat)
        assertEquals(WebtoonEyeLine.EYE_CONTACT_LOCKED, synced.eyeLine)
        assertEquals("俯身压制", synced.poseTemplateTag)

        // Two different speakers saying the same short word "嗯" must both survive
        val dualSynced = report.applyToComic(
            panel = panel,
            shot = shot,
            field = SyncField.DIALOGUE,
            extraBubbles = listOf(
                WebtoonExtraBubble(speaker = "沈砚", text = "嗯", style = WebtoonBubbleStyle.WHISPER_FLOATING),
                WebtoonExtraBubble(speaker = "林晚", text = "嗯", style = WebtoonBubbleStyle.WHISPER_FLOATING)
            )
        )
        assertEquals(2, dualSynced.bubbles.count { it.text == "嗯" && it.speaker.isNotBlank() })
    }

    @Test
    fun poseTemplate_persistsPreferredPreprocessor() {
        val tpl = WebtoonPoseTemplate(
            id = "t_depth",
            name = "交叠俯压",
            imagePath = "/tmp/p.png",
            preferredPreprocessor = ComfyUiControlNetPreprocessor.DEPTH
        )
        assertEquals(ComfyUiControlNetPreprocessor.DEPTH, tpl.preferredPreprocessor)
    }
}
