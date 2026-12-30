package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubblePlacementZone
import com.huangguo.drama.comic.ComicBubbleSubPanel
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.domain.PacingIssueKind
import com.huangguo.drama.domain.ShotPacingAndVarietyAnalyzer
import com.huangguo.drama.domain.V2PacingFrame
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonStoryboardLayoutV2Test {

    @Test
    fun comicScriptAdapter_parsesFullToptoonDirectorFields_andSupports80Panels() {
        val raw = """
            {
              "chapter_title": "第7话",
              "panels": [
                {
                  "aspect": "TALL_9_16",
                  "camera_angle": "仰拍近景",
                  "visual_prompt": "暗房暖光下双人贴近",
                  "shot_angle": "LOW_ANGLE",
                  "panel_rhythm": "LONG_EMOTION",
                  "lighting_preset": "DARK_ROOM_RIM",
                  "two_shot_staging": "WALL_PIN",
                  "dominant_character": "沈砚",
                  "spatial_anchor": "DOMINANT_TOP_RECEPTIVE_BOTTOM",
                  "height_contrast": "TALL_DOMINANT_PETITE_RECEPTIVE",
                  "wardrobe_state": "DISHEVELED_FLUSHED",
                  "character_wardrobe_states": {"沈砚": "NEAT", "林知夏": "OUTERWEAR_REMOVED"},
                  "micro_expression": "BITING_LIP_TENSE",
                  "detail_insert_focus": "HANDS_WRIST_GRIP",
                  "triad_layering": "DOORWAY_EAVESDROP",
                  "pov_mode": "OVER_SHOULDER_INTIMATE",
                  "bubble_style": "WHISPER_FLOATING",
                  "inner_monologue": "明明想推开，手却发软。",
                  "sfx_text": "扑通|哈啊…",
                  "gutter_transition": "FADE_TO_DARK",
                  "gutter_height_multiplier": 2.4,
                  "composite_layout": "DIAGONAL_SPLIT_LR",
                  "inset_focus_prompt": "眼神微颤",
                  "secondary_crop_focus_x": 0.78,
                  "secondary_crop_focus_y": 0.22,
                  "composite_secondary_ratio": 0.44,
                  "composite_diagonal_angle_offset": 0.12,
                  "action_beat": "CONTACT",
                  "eye_line": "LOOKING_UP",
                  "pose_template_tag": "壁咚",
                  "bubbles": [
                    {"speaker": "沈砚", "text": "别躲。", "type": "WHISPER", "anchor": "GUTTER_BOTTOM", "placement_zone": "GUTTER_BELOW"},
                    {"speaker": "林知夏", "text": "……", "type": "THOUGHT", "target_sub_panel": "SECONDARY"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val ch = ComicScriptAdapter.parseComicChapterFromLlmJson(raw, "p1", "c1", "第7话")
        val p = ch.panels.single()
        assertNotNull(p.director)
        assertEquals("LOW_ANGLE", p.director?.shotAngle)
        assertEquals("WALL_PIN", p.director?.twoShotStaging)
        assertEquals("沈砚", p.director?.dominantCharacterName)
        assertEquals("OUTERWEAR_REMOVED", p.director?.characterWardrobeStates?.get("林知夏"))
        assertEquals("BITING_LIP_TENSE", p.director?.microExpression)
        assertEquals("DOORWAY_EAVESDROP", p.director?.triadLayering)
        assertEquals("OVER_SHOULDER_INTIMATE", p.director?.povMode)
        assertEquals("明明想推开，手却发软。", p.director?.innerMonologue)
        assertEquals("扑通|哈啊…", p.director?.sfxText)
        assertEquals(WebtoonGutterTransition.FADE_TO_DARK, p.gutterTransition)
        assertEquals(WebtoonCompositeLayout.DIAGONAL_SPLIT_LR, p.compositeLayout)
        assertEquals(0.78f, p.secondaryCropFocusX, 0.001f)
        assertEquals(0.22f, p.secondaryCropFocusY, 0.001f)
        assertEquals(0.44f, p.compositeSecondaryRatio, 0.001f)
        assertEquals(0.12f, p.compositeDiagonalAngleOffset, 0.001f)
        assertEquals(ComicBubbleAnchor.GUTTER_BOTTOM, p.bubbles[0].anchor)
        assertEquals(ComicBubblePlacementZone.GUTTER_BELOW, p.bubbles[0].placementZone)
        assertEquals(ComicBubbleSubPanel.SECONDARY, p.bubbles[1].targetSubPanel)

        assertEquals(80, ComicScriptAdapter.MAX_LLM_PANELS)
        val highPrompt = ComicScriptAdapter.buildComicScriptMessages("长话", "雨夜。", targetPanelCount = 72)
        assertTrue(highPrompt[0].content.orEmpty().contains("72 格"))
    }

    @Test
    fun shotPacingAnalyzerV2_detectsPhaseGap_missingPause_axisJump_andWardrobeRegression() {
        val frames = listOf(
            V2PacingFrame(1, cameraAngle = "中景", sceneKey = "卧室", hasDialogue = true,
                actionBeat = WebtoonActionBeat.ANTICIPATION, eyeLine = WebtoonEyeLine.LOOKING_RIGHT,
                wardrobeState = "OUTERWEAR_REMOVED", characterKey = "A"),
            V2PacingFrame(2, cameraAngle = "特写", sceneKey = "卧室", hasDialogue = true,
                actionBeat = WebtoonActionBeat.PEAK, eyeLine = WebtoonEyeLine.LOOKING_RIGHT,
                wardrobeState = "SLIGHTLY_LOOSE", characterKey = "B"),
            V2PacingFrame(3, cameraAngle = "近景", sceneKey = "卧室", hasDialogue = true,
                actionBeat = WebtoonActionBeat.NONE, characterKey = "A")
        )
        val report = ShotPacingAndVarietyAnalyzer.analyzeV2(frames)
        val kinds = report.issues.map { it.kind }.toSet()
        assertTrue("应检测到动作相位断层: $kinds", PacingIssueKind.ACTION_BEAT_PHASE_GAP in kinds)
        assertTrue("应检测到高潮前缺静音留白: $kinds", PacingIssueKind.MISSING_PRE_PEAK_PAUSE in kinds)
        assertTrue("应检测到视线越轴跳切: $kinds", PacingIssueKind.EYELINE_AXIS_JUMP in kinds)
        assertTrue("应检测到着装阶段倒挂: $kinds", PacingIssueKind.WARDROBE_PROGRESSION_REGRESSION in kinds)
    }
}
