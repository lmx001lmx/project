package com.huangguo.drama.data

import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicCaption
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.comicImageSize
import com.huangguo.drama.data.remote.compactPromptForNaturalLanguageCloud
import com.huangguo.drama.data.remote.resolveCloudPromptBudget
import com.huangguo.drama.data.remote.sizedForAspect
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.domain.PacingIssueKind
import com.huangguo.drama.domain.ShotPacingAndVarietyAnalyzer
import com.huangguo.drama.domain.V2PacingFrame
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.ComicDirectorSnapshot
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WebtoonDualModelAuditFixesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cloudPromptCompactor_handlesCommaAndNewlineAndDifferentiatesModelBudgets() {
        assertTrue(resolveCloudPromptBudget("gpt-image-2.6-sunburst") > resolveCloudPromptBudget("agnes-image-2.5-flash"))
        assertEquals(1600, resolveCloudPromptBudget("gpt-image-2.6-sunburst"))
        assertEquals(1050, resolveCloudPromptBudget("agnes-image-2.5-flash"))

        val commaPrompt = buildString {
            append("Korean webtoon couple in moody bedroom, ")
            append((1..45).joinToString(", ") { "background detail filler token $it with rain glass" })
            append(", warm rim backlight, blush micro expression")
            append(", wardrobe state: INNERWEAR_HALF_OFF")
            append(", 第2张图用于角色林晚的身份参考")
            append(", no text, no watermark")
        }
        val compacted = compactPromptForNaturalLanguageCloud(commaPrompt, "agnes-image-2.5-flash", maxChars = 480)
        assertTrue("逗号长串应保留着装锁: $compacted", compacted.contains("wardrobe state"))
        assertTrue("逗号长串应保留参考图槽位映射: $compacted", compacted.contains("第2张图用于"))
        assertTrue("逗号长串应保留无文字约束: $compacted", compacted.contains("no text"))
        assertTrue("逗号长串应保留光影或微表情: $compacted", compacted.contains("backlight") || compacted.contains("blush"))
    }

    @Test
    fun cloudSizing_supportsExtendedWebtoonRatiosAndAgnesGrid() {
        assertEquals("640x1488", comicImageSize("9:21"))
        assertEquals("640x1280", comicImageSize("1:2"))
        assertEquals("896x1120", comicImageSize("4:5"))

        val agnesCfg = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "agnes-image-2.5-flash",
            size = "720x1280"
        )
        assertEquals("720x1280", sizedForAspect(agnesCfg, "720x1280", null))
        val aligned = sizedForAspect(agnesCfg, "725x1283", null)
        val (w, h) = aligned.split('x').map { it.toInt() }
        assertEquals("agnes 尺寸应按 16 像素对齐: $aligned", 0, w % 16)
        assertEquals("agnes 尺寸应按 16 像素对齐: $aligned", 0, h % 16)
    }

    @Test
    fun promptCompiler_includesV2DirectivesAndPositiveNoTextForCloudNl() {
        val project = DramaProject(
            id = "p1",
            title = "测试剧",
            logline = "测试",
            genre = DramaGenre.DOMINEERING_CEO,
            visualStyle = "韩漫厚涂"
        )
        val a = CharacterAsset(id = "c1", projectId = "p1", name = "沈砚", roleTag = "主角", appearancePrompt = "黑发", wardrobePrompt = "黑西装", outfitState = "黑西装")
        val b = CharacterAsset(id = "c2", projectId = "p1", name = "林晚", roleTag = "主角", appearancePrompt = "长发", wardrobePrompt = "白裙", outfitState = "白裙")
        val shot = StoryboardShot(
            id = "s1",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 1,
            scale = ShotScale.CU,
            characterIds = listOf("c1", "c2"),
            visualPrompt = "两人近距离对峙",
            dialogue = ""
        )
        val compiled = PromptCompiler.compileKeyframePrompt(
            project = project,
            shot = shot,
            characters = listOf(a, b),
            includeInlineNegativeClause = false,
            preserveNoTextConstraint = true,
            actionBeat = WebtoonActionBeat.CONTACT,
            eyeLine = WebtoonEyeLine.EYE_CONTACT_LOCKED,
            gutterTransition = WebtoonGutterTransition.FADE_TO_DARK
        )
        assertTrue(compiled.contains("纯画面无文字、无水印、无气泡"))
        assertTrue(compiled.contains("转场留白节奏：${WebtoonGutterTransition.FADE_TO_DARK.label}"))
        assertTrue(compiled.contains("180°轴线双人近景正反打"))
        assertTrue(compiled.contains(WebtoonActionBeat.CONTACT.promptDirective.take(6)))
        assertTrue(compiled.contains(WebtoonEyeLine.EYE_CONTACT_LOCKED.promptDirective.take(6)))
    }

    @Test
    fun generatedShotItem_acceptsSnakeCaseAliasesFromToptoonRules() {
        val json = Json { ignoreUnknownKeys = true }
        val item = json.decodeFromString(
            GeneratedShotItem.serializer(),
            """{"scale":"CU","inner_monologue":"别回头","pov_mode":"FIRST_PERSON_SUBJECTIVE","sfx_text":"扑通","action_beat":"PEAK","eye_line":"LOOKING_UP"}"""
        )
        assertEquals("别回头", item.innerMonologue)
        assertEquals("FIRST_PERSON_SUBJECTIVE", item.povMode)
        assertEquals("扑通", item.sfxText)
        assertEquals("PEAK", item.actionBeat)
        assertEquals("LOOKING_UP", item.eyeLine)
    }

    @Test
    fun comicScriptAdapter_parsesHookEndingModelOverrideAndVerticalWebtoonFirstPanel() {
        val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(
            rawText = """
                {
                  "chapter_title": "暗潮",
                  "hook_ending": "门外突然响起未婚夫的脚步声",
                  "panels": [
                    {
                      "visual_prompt": "雨夜走廊对视",
                      "model_override": "gpt-image-2.6-sunburst"
                    }
                  ]
                }
            """.trimIndent(),
            projectId = "p1",
            chapterId = "c1",
            chapterTitle = "暗潮",
            format = ComicFormat.WEBTOON_STRIP
        )
        assertEquals("门外突然响起未婚夫的脚步声", chapter.hookEnding)
        assertEquals("gpt-image-2.6-sunburst", chapter.panels.single().modelOverride)

        val offline = ComicScriptAdapter.adaptChapterOffline(
            projectId = "p1",
            chapterId = "c2",
            chapterTitle = "开场",
            chapterText = "雨夜他站在落地窗前沉默不语。她缓缓走近，心跳如鼓。",
            format = ComicFormat.WEBTOON_STRIP
        )
        assertEquals("条漫首格应默认竖幅而非横幅", ComicPanelAspect.TALL_9_16, offline.panels.first().aspect)
    }

    @Test
    fun pipelineHelpers_keepHigherScoreOnRepairRegression_chainDependencies_andBindCloudDualSubjects() {
        val first = ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "a", imagePath = "/tmp/first.png", status = ComicPanelStatus.READY, qualityScore = 76)
        val firstReport = ComicPanelQualityReport(panelId = "p0", panelIndex = 0, passed = false, score = 76, summary = "轻微瑕疵", status = ComicQualityStatus.VISION_FAILED)
        val repaired = first.copy(imagePath = "/tmp/repaired.png", qualityScore = 52)
        val recheck = ComicPanelQualityReport(panelId = "p0", panelIndex = 0, passed = false, score = 52, summary = "画面严重崩坏", status = ComicQualityStatus.VISION_FAILED)
        val kept = ComicGenerationPipeline.chooseRepairedOrKeepOriginal(first, firstReport, repaired, recheck, "repair")
        assertEquals("/tmp/first.png", kept.imagePath)
        assertEquals(listOf("/tmp/repaired.png"), kept.historyImagePaths)
        assertTrue(kept.failureReason.contains("76→52"))

        val p0 = ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "走廊", sceneName = "卧室", characterNames = listOf("林晚"))
        val p1 = ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "低头", sceneName = "卧室", characterNames = listOf("林晚"))
        val p2 = ComicPanel(id = "p2", panelIndex = 2, visualPrompt = "切场", sceneName = "办公室", characterNames = listOf("沈砚"))
        val p3 = ComicPanel(id = "p3", panelIndex = 3, visualPrompt = "走近", sceneName = "办公室", characterNames = listOf("沈砚"))
        val chains = ComicGenerationPipeline.buildDependencyChains(listOf(p0, p1, p2, p3))
        assertEquals(listOf(listOf("p0", "p1"), listOf("p2", "p3")), chains.map { c -> c.map { it.id } })

        val dual = ComicPanel(
            id = "d1",
            panelIndex = 0,
            visualPrompt = "壁咚",
            characterNames = listOf("沈砚", "林晚"),
            director = ComicDirectorSnapshot(
                spatialAnchor = "DOMINANT_RIGHT_RECEPTIVE_LEFT",
                wardrobeState = "SLIGHTLY_LOOSE",
                characterWardrobeStates = mapOf("林晚" to "OUTERWEAR_REMOVED")
            )
        )
        val binding = ComicGenerationPipeline.buildCloudDualCharacterSpatialBinding(
            dual,
            listOf(
                ComicImageBinding.character("/a.png", "沈砚"),
                ComicImageBinding.character("/b.png", "林晚", preserveWardrobe = false)
            )
        )
        assertTrue(binding.contains("image 2 -> left subject 林晚"))
        assertTrue(binding.contains("image 1 -> right subject 沈砚"))
        assertTrue(binding.contains("OUTERWEAR_REMOVED"))
    }

    @Test
    fun storeApplyBubbleStyle_preservesExistingCaptionAndSyncsExtraFields() {
        val store = ComicBookStore(tempFolder.root)
        val panel = ComicPanel(
            id = "p0",
            panelIndex = 0,
            visualPrompt = "test",
            bubbles = listOf(
                ComicSpeechBubble(id = "b1", text = "你好", type = ComicBubbleType.SPEECH, caption = ComicCaption.BLUE)
            )
        )
        val ch = ComicChapter("ch1", "proj", 1, "test", ComicFormat.WEBTOON_STRIP, panels = listOf(panel))
        val saved = store.saveChapter(ch)
        val updated = checkNotNull(
            store.applyBubbleStyleToChapter("proj", "ch1", fontScale = 1.2f, verticalTextOverride = false, expectedChapter = saved, caption = null)
        )
        assertEquals("未显式修改时不应清空既有 caption", ComicCaption.BLUE, updated.panels.single().bubbles.single().caption)
        assertEquals(1.2f, updated.panels.single().bubbles.single().fontScale, 0.001f)
    }

    @Test
    fun pacingAnalyzerProofreaderAndWarmGlow_workAsExpected() {
        val frames = listOf(
            V2PacingFrame(
                shotIndex = 1,
                sceneKey = "room",
                eyeLine = WebtoonEyeLine.LOOKING_LEFT,
                spatialAnchor = "DOMINANT_LEFT_RECEPTIVE_RIGHT"
            )
        )
        val report = ShotPacingAndVarietyAnalyzer.analyzeV2(frames)
        assertTrue(report.issues.any { it.kind == PacingIssueKind.EYELINE_AXIS_JUMP && it.message.contains("站位锚点") })

        val shots = listOf(
            StoryboardShot(id = "s0", episodeId = "e", projectId = "p", shotIndex = 1, scale = ShotScale.WS, visualPrompt = "a", dialogue = "走"),
            StoryboardShot(id = "s1", episodeId = "e", projectId = "p", shotIndex = 2, scale = ShotScale.WS, visualPrompt = "b", dialogue = "走"),
            StoryboardShot(id = "s2", episodeId = "e", projectId = "p", shotIndex = 3, scale = ShotScale.WS, visualPrompt = "c", dialogue = "走"),
            StoryboardShot(id = "s3", episodeId = "e", projectId = "p", shotIndex = 4, scale = ShotScale.WS, visualPrompt = "静音喘息", dialogue = "", narration = "")
        )
        val diversified = ShotPacingAndVarietyAnalyzer.autoDiversify(shots)
        assertEquals("静音呼吸格不应被自动改写景别", ShotScale.WS, diversified[3].scale)

        assertEquals(25, DialogueProofreader.DEFAULT_MAX_WEBTOON_BUBBLE_CHARS)
        val proof = DialogueProofreader.proofreadComicChapter(
            ComicChapter(
                id = "c",
                projectId = "p",
                chapterNumber = 1,
                title = "t",
                panels = listOf(
                    ComicPanel(
                        id = "p0",
                        panelIndex = 0,
                        visualPrompt = "v",
                        bubbles = listOf(ComicSpeechBubble(id = "b", text = "我心想他怎么会这么冷漠", type = ComicBubbleType.NARRATION))
                    )
                )
            )
        )
        assertTrue(proof.flatMap { it.issues }.any { it.kind == "MONOLOGUE_IN_NARRATION" })
        assertTrue(ComicTonePostProcess(warmGlowStrength = 0.25f).hasEffect())
        assertFalse(ComicTonePostProcess(contrast = 1.0f).hasEffect())
    }
}
