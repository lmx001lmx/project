package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.data.remote.ArcChapterDigest
import com.huangguo.drama.data.remote.ArcTreatmentPlanner
import com.huangguo.drama.data.remote.ChapterScriptMode
import com.huangguo.drama.data.remote.ComfyDanbooruTagCompiler
import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.data.remote.NovelSourcePlan
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebtoonEightDeepFixesTest {

    @Test
    fun toptoonVisualMode_allowsConciseRewriteWhileEnforcingCoverage() {
        val source = "窗外雨声淅沥，他沉默良久，心中百感交集。\"别怕。\""
        val plan = NovelSourcePlan(source, ChapterScriptMode.TOPTOON_VISUAL, chapterNumber = 1, baseOffset = 0, needsCreativeText = false)
        assertTrue(plan.creative)
        assertTrue(plan.instructions.contains("顶通商业节奏改编"))
        assertTrue(plan.instructions.contains("静音呼吸格"))
    }

    @Test
    fun arcTreatment_recognizesToptoonClimaxAndModernProps() {
        val chapters = (1..12).map { ep ->
            ArcChapterDigest(
                episodeNumber = ep,
                title = if (ep == 11) "修罗场撞破" else "第${ep}话",
                synopsis = when (ep) {
                    11 -> "门外撞破越界试探与把柄条件交换，瞬间失控"
                    3 -> "他扯松领带，把房卡和离婚协议放在红酒酒杯旁"
                    else -> "日常对话"
                }
            )
        }
        val plan = ArcTreatmentPlanner.buildLocalBaselinePlan("p_toptoon", chapters, defaultTargetShotCount = 40)
        assertEquals(11, plan.chapterPlans.first { it.isClimaxAnchor }.episodeNumber)
        val lookahead = plan.planFor(1)?.lookaheadPropsOrCostumes.orEmpty()
        assertTrue(lookahead.contains("领带"))
        assertTrue(lookahead.contains("房卡"))
        assertTrue(lookahead.contains("离婚协议"))
        assertTrue(lookahead.contains("红酒"))
    }

    @Test
    fun tensionPresetsAndAutoLockBackwardCompatibility() {
        assertTrue(WebtoonTensionArcPreset.entries.contains(WebtoonTensionArcPreset.COMEDY_TO_HEAT))
        assertTrue(WebtoonTensionArcPreset.entries.contains(WebtoonTensionArcPreset.LEVERAGE_EXCHANGE))
        assertTrue(WebtoonTensionArcPreset.entries.contains(WebtoonTensionArcPreset.MULTI_LINE_SHURABA))

        val legacyJson = """{"projectId":"p1","tensionArcPreset":"SLOW_BURN_PULL","relationships":[]}"""
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString<ProjectWebtoonScriptState>(legacyJson)
        assertFalse(decoded.autoLockProposals)
        assertEquals(WebtoonTensionArcPreset.SLOW_BURN_PULL, decoded.tensionArcPreset)
    }

    @Test
    fun parseShotDirectionHint_parsesAllExtendedDirectorFields() {
        val chars = listOf(
            CharacterAsset("c_shen", "p1", "沈砚", "男主", "", ""),
            CharacterAsset("c_lin", "p1", "林晚", "女主", "", "")
        )
        val item = GeneratedShotItem(
            shotAngle = "LOW_ANGLE",
            panelRhythm = "FULL_BLEED_HERO",
            lightingPreset = "DARK_ROOM_RIM",
            twoShotStaging = "WALL_PIN",
            dominantCharacterId = "沈砚",
            spatialAnchor = "DOMINANT_LEFT_RECEPTIVE_RIGHT",
            heightContrast = "TALL_DOMINANT_PETITE_RECEPTIVE",
            wardrobeState = "INNERWEAR_HALF_OFF",
            characterWardrobeStates = mapOf("沈砚" to "OUTERWEAR_REMOVED", "林晚" to "INNERWEAR_HALF_OFF"),
            microExpression = "BITING_LIP_TENSE",
            detailInsertFocus = "NECK_COLLARBONE",
            triadLayering = "DOORWAY_EAVESDROP",
            gutterTransition = "FADE_TO_DARK",
            gutterHeightMultiplier = 2.6f,
            compositeLayout = "INSET_BOTTOM_RIGHT",
            insetFocusPrompt = "特写紧攥床单的手指",
            actionBeat = "PEAK",
            eyeLine = "LOOKING_DOWN",
            poseTemplateTag = "壁咚"
        )
        val hint = LlmScriptGenerator.parseShotDirectionHint(item, chars)
        assertNotNull(hint)
        hint!!
        assertEquals(WebtoonLightingPreset.DARK_ROOM_RIM, hint.lightingPreset)
        assertEquals("c_shen", hint.dominantCharacterId)
        assertEquals(TwoShotSpatialAnchor.DOMINANT_LEFT_RECEPTIVE_RIGHT, hint.spatialAnchor)
        assertEquals(TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE, hint.heightContrast)
        assertEquals(WardrobeDishevelment.OUTERWEAR_REMOVED, hint.characterWardrobeStates["c_shen"])
        assertEquals(WardrobeDishevelment.INNERWEAR_HALF_OFF, hint.characterWardrobeStates["c_lin"])
        assertEquals(WebtoonGutterTransition.FADE_TO_DARK, hint.gutterTransition)
        assertEquals(2.6f, hint.gutterHeightMultiplier, 0.001f)
        assertEquals(WebtoonCompositeLayout.INSET_BOTTOM_RIGHT, hint.compositeLayout)
        assertEquals("特写紧攥床单的手指", hint.insetFocusPrompt)
        assertEquals(WebtoonActionBeat.PEAK, hint.actionBeat)
        assertEquals(WebtoonEyeLine.LOOKING_DOWN, hint.eyeLine)
        assertEquals("壁咚", hint.poseTemplateTag)
    }

    @Test
    fun continuation_forwardsTensionArcRelationshipAndVoiceContext() = runTest {
        val server = MockWebServer()
        try {
            val replyBody = """
                {
                  "storyMemorySummary": "续写记忆",
                  "characters": [{"name":"沈砚","roleTag":"男主","appearancePrompt":"黑发","wardrobePrompt":"西装"}],
                  "scenes": [{"name":"卧室","environmentPrompt":"暗室","lightingStyle":"暖光"}],
                  "episodes": [{
                    "episodeNumber": 2,
                    "title": "第2章",
                    "synopsis": "升温",
                    "shots": [{"scale":"CU","characterName":"沈砚","sceneName":"卧室","visualPrompt":"俯身凝视","dialogue":"过来。"}]
                  }]
                }
            """.trimIndent()
            server.enqueue(
                MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":${JsonPrimitive(replyBody)}}}]}""")
            )
            val generator = LlmScriptGenerator(com.huangguo.drama.data.remote.HttpAdapterSupport(OkHttpClient())).apply {
                defaultBudgetGate = { _, _ -> }
            }
            val project = DramaProject("p1", "暗潮", DramaGenre.DOMINEERING_CEO, "")
            val prev = Episode("e1", "p1", 1, "初遇", "梗概")
            generator.generateNextEpisodeContinuation(
                config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "k"),
                project = project,
                previousEpisodes = listOf(prev),
                characters = emptyList(),
                scenes = emptyList(),
                tensionArcPreset = WebtoonTensionArcPreset.LEVERAGE_EXCHANGE,
                relationshipContext = "【关系卡】沈砚×林晚：越界亲密",
                characterVoiceContext = "【说话指纹】沈砚：冷淡祈使短句"
            )
            val sent = server.takeRequest().body.readUtf8()
            assertTrue(sent.contains("把柄/条件交换型压迫"))
            assertTrue(sent.contains("沈砚×林晚：越界亲密"))
            assertTrue(sent.contains("冷淡祈使短句"))
            assertTrue(sent.contains("gutterTransition"))
            assertTrue(sent.contains("actionBeat"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun comicScriptAdapter_injectsToptoonRulesAndParsesLayoutFields() {
        val messages = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "暗室",
            chapterText = "他逼近她耳侧。",
            format = ComicFormat.WEBTOON_STRIP,
            tensionArcGuidance = "遵循反差升温阶梯",
            relationshipContext = "【关系卡】沈砚×林晚",
            characterVoiceContext = "【说话指纹】御姐慵懒反问"
        )
        val sys = messages[0].content.orEmpty()
        assertTrue(sys.contains("条漫节奏配额"))
        assertTrue(sys.contains("反差升温"))
        assertTrue(sys.contains("沈砚×林晚"))
        assertTrue(sys.contains("御姐慵懒反问"))
        assertTrue(sys.contains("gutter_transition"))
        assertTrue(sys.contains("composite_layout"))

        val json = """
            {
              "chapter_title": "暗室",
              "panels": [
                {
                  "aspect": "TALL_9_16",
                  "camera_angle": "低角度仰拍",
                  "visual_prompt": "暗室双人近距对峙，纯画面无文字",
                  "gutter_transition": "FADE_TO_DARK",
                  "gutter_height_multiplier": 2.4,
                  "composite_layout": "DIAGONAL_SPLIT_LR",
                  "bubbles": []
                }
              ]
            }
        """.trimIndent()
        val parsed = ComicScriptAdapter.parseComicChapterFromLlmJson(json, "p1", "c1", "暗室")
        val panel = parsed.panels.single()
        assertEquals(WebtoonGutterTransition.FADE_TO_DARK, panel.gutterTransition)
        assertEquals(2.4f, panel.gutterHeightMultiplier, 0.001f)
        assertEquals(WebtoonCompositeLayout.DIAGONAL_SPLIT_LR, panel.compositeLayout)
    }

    @Test
    fun rhythmAuditor_flagsWaveformActionBeatAndEyelineIssues() {
        val shots = (1..8).map { i ->
            StoryboardShot(
                id = "s$i",
                episodeId = "e1",
                projectId = "p1",
                shotIndex = i,
                scale = ShotScale.MS,
                characterIds = listOf("c1"),
                sceneId = "sc1",
                visualPrompt = "室内对话",
                dialogue = "台词$i"
            )
        }
        val settings = mapOf(
            "s1" to ShotImageSettings(actionBeat = WebtoonActionBeat.CONTACT, eyeLine = WebtoonEyeLine.LOOKING_LEFT),
            "s2" to ShotImageSettings(actionBeat = WebtoonActionBeat.CONTACT, eyeLine = WebtoonEyeLine.LOOKING_RIGHT),
            "s3" to ShotImageSettings(actionBeat = WebtoonActionBeat.CONTACT),
            "s8" to ShotImageSettings(actionBeat = WebtoonActionBeat.PEAK)
        )
        val report = WebtoonRhythmAuditor.audit(shots, settings)
        val kinds = report.issues.map { it.kind }.toSet()
        assertTrue(kinds.contains(WebtoonRhythmIssueKind.FLAT_ACTION_BEAT_STREAK))
        assertTrue(kinds.contains(WebtoonRhythmIssueKind.EYELINE_JUMP))
        assertTrue(kinds.contains(WebtoonRhythmIssueKind.MISSING_PRE_ESCALATION_PAUSE))

        val weakTailReport = WebtoonRhythmAuditor.audit(shots, emptyMap())
        val weakKinds = weakTailReport.issues.map { it.kind }.toSet()
        assertTrue(weakKinds.contains(WebtoonRhythmIssueKind.DAILY_BUILDUP_TOO_LONG))
        assertTrue(weakKinds.contains(WebtoonRhythmIssueKind.WEAK_ENDING_HOOK))
    }

    @Test
    fun comfyStructuredTags_andPoseTemplateMatcher_workWithoutChineseRegex() {
        val settings = ShotImageSettings(
            twoShotStaging = TwoShotStaging.WALL_PIN,
            heightContrast = TwoShotHeightContrast.TALL_DOMINANT_PETITE_RECEPTIVE,
            detailInsertFocus = DetailInsertFocus.HANDS_WRIST_GRIP,
            triadLayering = TriadSceneLayering.DOORWAY_EAVESDROP,
            actionBeat = WebtoonActionBeat.CONTACT,
            eyeLine = WebtoonEyeLine.EYE_CONTACT_LOCKED,
            characterWardrobeStates = mapOf(
                "c1" to WardrobeDishevelment.OUTERWEAR_REMOVED,
                "c2" to WardrobeDishevelment.INNERWEAR_HALF_OFF
            ),
            poseTemplateTag = "壁咚"
        )
        val (posTags, negTags) = settings.extractComfyStructuredTags(shotCharacterCount = 2)
        val (enhancedPos, enhancedNeg) = ComfyDanbooruTagCompiler.enhanceForModelFamily(
            modelName = "waiNSFWIllustrious_v140.safetensors",
            cleanPositive = "two characters in dim hallway",
            cleanNegative = "",
            structuredPositiveTags = posTags,
            structuredNegativeTags = negTags
        )
        assertTrue(enhancedPos.contains("kabedon"))
        assertTrue(enhancedPos.contains("size difference"))
        assertTrue(enhancedPos.contains("peeking through doorway"))
        assertTrue(enhancedPos.contains("gripping wrist"))
        assertTrue(enhancedPos.contains("intense eye contact"))
        assertTrue(enhancedNeg.contains("face"))
        assertTrue(enhancedNeg.contains("clothed"))

        val tplA = WebtoonPoseTemplate(id = "t1", name = "雨夜壁咚", categoryTag = "压迫", imagePath = "/tmp/a.png", twoShotStaging = TwoShotStaging.WALL_PIN)
        val tplB = WebtoonPoseTemplate(id = "t2", name = "背后环抱", categoryTag = "亲密", imagePath = "/tmp/b.png", twoShotStaging = TwoShotStaging.BACK_HUG)
        assertEquals("t1", findMatchingPoseTemplate(settings, listOf(tplB, tplA))?.id)
        assertEquals("t2", findMatchingPoseTemplate(ShotImageSettings(twoShotStaging = TwoShotStaging.BACK_HUG), listOf(tplA, tplB))?.id)
    }
}
