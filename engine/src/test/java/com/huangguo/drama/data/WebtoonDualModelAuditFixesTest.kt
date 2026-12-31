package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentTokenUsage
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.VisionDefectBox
import com.huangguo.drama.comic.ComicBookPublishConfig
import com.huangguo.drama.comic.ComicBookStore
import com.huangguo.drama.comic.ComicExportFormat
import com.huangguo.drama.comic.ComicPublishPreferencesStore
import com.huangguo.drama.comic.ComicReferenceKind
import com.huangguo.drama.comic.ComicToneHarmonizer
import com.huangguo.drama.comic.applyModelAwareReferenceLimit
import com.huangguo.drama.comic.modelAwareReferenceLimit
import com.huangguo.drama.comic.applyPanelModelOverride
import com.huangguo.drama.comic.fallbackImageCallCostCny
import com.huangguo.drama.comic.primaryDefectCropHint
import com.huangguo.drama.data.remote.isImageModerationRefusal
import com.huangguo.drama.data.remote.remapReferenceIndicesInPrompt
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.ActualCostLedgerEntry
import com.huangguo.drama.data.ActualCostLedgerAnalyzer
import com.huangguo.drama.comic.ComicBubbleAnchor
import com.huangguo.drama.comic.ComicBubblePlacementZone
import com.huangguo.drama.comic.ComicBubbleType
import com.huangguo.drama.comic.ComicCaption
import com.huangguo.drama.comic.ComicChapter
import com.huangguo.drama.comic.ComicFormat
import com.huangguo.drama.comic.ComicImageBinding
import com.huangguo.drama.comic.ComicLayoutEngine
import com.huangguo.drama.comic.ComicPanel
import com.huangguo.drama.comic.ComicPanelAspect
import com.huangguo.drama.comic.ComicPanelQualityReport
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.ComicScriptAdapter
import com.huangguo.drama.comic.ComicSpeechBubble
import com.huangguo.drama.comic.ComicTonePostProcess
import com.huangguo.drama.comic.shouldCarryPreviousPanelReference
import com.huangguo.drama.data.remote.GeneratedShotItem
import com.huangguo.drama.data.remote.GeneratedStoryboardBundle
import com.huangguo.drama.data.remote.PromptCompiler
import com.huangguo.drama.data.remote.comicImageSize
import com.huangguo.drama.data.remote.compactPromptForNaturalLanguageCloud
import com.huangguo.drama.data.remote.resolveCloudPromptBudget
import com.huangguo.drama.data.remote.sizedForAspect
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.domain.NovelChapterParser
import com.huangguo.drama.domain.PacingIssueKind
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.PromptSafetyLintChecker
import com.huangguo.drama.domain.model.Episode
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
import kotlinx.serialization.encodeToString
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
        assertEquals("624x1456", comicImageSize("9:21"))
        assertEquals("640x1280", comicImageSize("1:2"))
        assertEquals("896x1120", comicImageSize("4:5"))
        assertEquals(ComicPanelAspect.TALL_9_21, ComicScriptAdapter.parsePanelAspect("9:21", ComicFormat.WEBTOON_STRIP))
        assertEquals(ComicPanelAspect.TALL_1_2, ComicScriptAdapter.parsePanelAspect("1:2", ComicFormat.WEBTOON_STRIP))
        assertEquals(ComicPanelAspect.PORTRAIT_4_5, ComicScriptAdapter.parsePanelAspect("4:5", ComicFormat.WEBTOON_STRIP))
        assertEquals("9:21", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.TALL_9_21))
        assertEquals("1:2", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.TALL_1_2))
        assertEquals("4:5", ComicGenerationPipeline.mapPanelAspectToRatio(ComicPanelAspect.PORTRAIT_4_5))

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
        assertFalse("留白转场元数据不应泄漏进单格生图提示词: $compiled", compiled.contains("转场留白节奏"))
        assertTrue(compiled.contains("180°轴线双人近景正反打"))
        assertTrue(compiled.contains(WebtoonActionBeat.CONTACT.promptDirective.take(6)))
        assertTrue(compiled.contains(WebtoonEyeLine.EYE_CONTACT_LOCKED.promptDirective.take(6)))
    }

    @Test
    fun generatedShotItem_acceptsSnakeCaseAliasesFromToptoonRules() {
        val json = Json { ignoreUnknownKeys = true }
        val item = json.decodeFromString(
            GeneratedShotItem.serializer(),
            """{"scale":"CU","source_ids":["S001"],"inner_monologue":"别回头","pov_mode":"FIRST_PERSON_SUBJECTIVE","sfx_text":"扑通","action_beat":"PEAK","eye_line":"LOOKING_UP"}"""
        )
        assertEquals(listOf("S001"), item.sourceIds)
        assertEquals("别回头", item.innerMonologue)
        assertEquals("FIRST_PERSON_SUBJECTIVE", item.povMode)
        assertEquals("扑通", item.sfxText)
        assertEquals("PEAK", item.actionBeat)
        assertEquals("LOOKING_UP", item.eyeLine)

        val bundle = json.decodeFromString(
            GeneratedStoryboardBundle.serializer(),
            """{"story_memory_summary":"记忆","characters":[{"name":"林晚","role_tag":"主角","appearance_prompt":"黑长直"}],"scenes":[{"name":"卧室","environment_prompt":"暖灯","lighting_style":"柔光"}],"episodes":[{"episode_number":2,"hook_ending":"门口响动","story_memory_summary":"推进","shots":[{"source_ids":["S001"]}]}]}"""
        )
        assertEquals("记忆", bundle.storyMemorySummary)
        assertEquals("主角", bundle.characters.single().roleTag)
        assertEquals("暖灯", bundle.scenes.single().environmentPrompt)
        assertEquals(2, bundle.episodes.single().episodeNumber)
        assertEquals("门口响动", bundle.episodes.single().hookEnding)
        assertEquals(listOf("S001"), bundle.episodes.single().shots.single().sourceIds)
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

        val shoutChapter = ComicScriptAdapter.adaptChapterOffline(
            projectId = "p1",
            chapterId = "c3",
            chapterTitle = "争执",
            chapterText = "开场。他怒吼道：「滚出去！」尾声。",
            format = ComicFormat.WEBTOON_STRIP
        )
        assertTrue("条漫内尖叫气泡不应强制插入 21:9 横条", shoutChapter.panels.none { it.aspect == ComicPanelAspect.ULTRAWIDE_21_9 })

        val ko = NovelChapterParser.parsePlainText("제1화 첫만남\n내용입니다.\n\n프롤로그\n시작.")
        assertTrue("应识别韩文章节标题", ko.chapters.size >= 2)
        val koBracket = NovelChapterParser.parsePlainText("[1화] 시작\n내용입니다.\n\n【제2화】 갈등\n계속.")
        assertTrue("应识别括号韩文章节标题", koBracket.chapters.size >= 2)
        val promptSchema = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "测试",
            chapterText = "雨夜走廊。",
            artStyle = com.huangguo.drama.comic.ComicArtStyle.MANHWA_PAINTED,
            format = ComicFormat.WEBTOON_STRIP
        ).first().content.orEmpty()
        assertTrue(promptSchema.contains("PORTRAIT_4_5"))
        assertTrue(promptSchema.contains("TALL_1_2"))
        assertTrue(promptSchema.contains("TALL_9_21"))
        assertTrue(promptSchema.contains("hook_ending"))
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

        val tiedReport = recheck.copy(score = 76)
        val tiedResult = ComicGenerationPipeline.chooseRepairedOrKeepOriginal(first, firstReport, repaired, tiedReport, "repair")
        assertEquals("同分失败保持既有返修恢复语义（ComicProductionRecoveryTest 契约）", "/tmp/repaired.png", tiedResult.imagePath)

        val p0 = ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "走廊", sceneName = "卧室", characterNames = listOf("林晚"))
        val p1 = ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "低头", sceneName = "卧室", characterNames = listOf("林晚"))
        val p2 = ComicPanel(id = "p2", panelIndex = 2, visualPrompt = "切场", sceneName = "办公室", characterNames = listOf("沈砚"))
        val p3 = ComicPanel(id = "p3", panelIndex = 3, visualPrompt = "走近", sceneName = "办公室", characterNames = listOf("沈砚"))
        val chains = ComicGenerationPipeline.buildDependencyChains(listOf(p0, p1, p2, p3))
        assertEquals(listOf(listOf("p0", "p1"), listOf("p2", "p3")), chains.map { c -> c.map { it.id } })
        assertFalse("无交集换人镜头应自动断开上一格参考", shouldCarryPreviousPanelReference(p0, p0.copy(id = "p0b", panelIndex = 1, characterNames = listOf("沈砚"))))

        val dual = ComicPanel(
            id = "d1",
            panelIndex = 0,
            visualPrompt = "壁咚",
            characterNames = listOf("沈砚", "林晚", "顾洲"),
            director = ComicDirectorSnapshot(
                dominantCharacterName = "林晚",
                spatialAnchor = "DOMINANT_RIGHT_RECEPTIVE_LEFT",
                wardrobeState = "SLIGHTLY_LOOSE",
                characterWardrobeStates = mapOf("林晚" to "OUTERWEAR_REMOVED")
            )
        )
        // Duplicate /a.png must be deduplicated so image indices align with uploadImageEdit.
        val binding = ComicGenerationPipeline.buildCloudDualCharacterSpatialBinding(
            dual,
            listOf(
                ComicImageBinding.character("/a.png", "沈砚"),
                ComicImageBinding.character("/a.png", "沈砚"),
                ComicImageBinding.character("/b.png", "林晚", preserveWardrobe = false),
                ComicImageBinding.character("/c.png", "顾洲")
            )
        )
        assertTrue("dominant=林晚且RIGHT应把林晚放右侧: $binding", binding.contains("image 2 -> right subject 林晚"))
        assertTrue("沈砚应在左侧且槽位为1: $binding", binding.contains("image 1 -> left subject 沈砚"))
        assertTrue("三人局应绑定第三角色去重槽位3: $binding", binding.contains("image 3 -> background/third subject 顾洲"))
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

        val moved = checkNotNull(
            store.applyBubbleStyleToChapter(
                "proj", "ch1", fontScale = 1.0f, verticalTextOverride = false,
                expectedChapter = updated, placementZone = ComicBubblePlacementZone.GUTTER_ABOVE
            )
        )
        assertEquals(ComicBubbleAnchor.GUTTER_TOP, moved.panels.single().bubbles.single().anchor)

        val protectedChunks = ComicLayoutEngine.sliceStripChunksWithVariableGutters(
            panelHeights = listOf(1000, 1000, 1000),
            gutterHeightsAfterPanel = listOf(100, 100),
            maxChunkHeightPx = 2200,
            protectedBreakAfter = setOf(1)
        )
        assertEquals("保护边界 1 时应回退到 0|1..2 避免切穿跨格气泡", listOf(0..0, 1..2), protectedChunks)

        val linted = PromptSafetyLintChecker.sanitizePrompt(
            "主画面${"背景修饰".repeat(40)}。wardrobe state: OUTERWEAR_REMOVED。no text",
            maxPromptLength = 120
        )
        assertTrue("超长缩短应保留末尾硬锁: $linted", linted.contains("wardrobe state"))
        assertTrue("超长缩短应保留无文字约束: $linted", linted.contains("no text"))

        val baseCfg = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "gpt-image-2.6-sunburst", quality = "high")
        assertFalse(baseCfg.sameBillingRoute(baseCfg.copy(quality = "medium")))
        assertFalse(baseCfg.sameBillingRoute(baseCfg.copy(outputFormat = "webp")))
        assertFalse(baseCfg.sameBillingRoute(baseCfg.copy(inputFidelity = "high")))

        val carryover = DialogueProofreader.extractEpisodeCarryover(
            shots = listOf(
                StoryboardShot(id = "a1", episodeId = "e1", projectId = "p1", shotIndex = 1, scale = ShotScale.MS, characterIds = listOf("c1"), visualPrompt = "湿发滴水", dialogue = ""),
                StoryboardShot(id = "a2", episodeId = "e1", projectId = "p1", shotIndex = 2, scale = ShotScale.MS, characterIds = listOf("c2"), visualPrompt = "红痕明显", dialogue = ""),
                StoryboardShot(id = "a3", episodeId = "e1", projectId = "p1", shotIndex = 3, scale = ShotScale.MS, characterIds = listOf("c1"), visualPrompt = "吹干头发", dialogue = "")
            ),
            characters = listOf(
                CharacterAsset(id = "c1", projectId = "p1", name = "甲", roleTag = "主角", appearancePrompt = "", wardrobePrompt = ""),
                CharacterAsset(id = "c2", projectId = "p1", name = "乙", roleTag = "主角", appearancePrompt = "", wardrobePrompt = "")
            )
        )
        assertTrue("甲吹干头发后乙的红痕归属仍应保留", carryover.physicalTracesByCharacter["c2"]?.contains("红痕") == true)
        assertFalse("甲自己的湿发应被清除", carryover.physicalTracesByCharacter.containsKey("c1"))

        val ep2Issues = DialogueProofreader.proofreadChapter(
            episode = Episode(id = "e2", projectId = "p1", episodeNumber = 2, title = "t", synopsis = "s"),
            shots = listOf(
                StoryboardShot(id = "b1", episodeId = "e2", projectId = "p1", shotIndex = 1, scale = ShotScale.MS, characterIds = listOf("c1"), visualPrompt = "甲吹干头发整理衬衫", dialogue = "走吧"),
                StoryboardShot(id = "b2", episodeId = "e2", projectId = "p1", shotIndex = 2, scale = ShotScale.CU, characterIds = listOf("c2"), visualPrompt = "乙抬头看向窗外", dialogue = "嗯")
            ),
            characters = listOf(
                CharacterAsset(id = "c1", projectId = "p1", name = "甲", roleTag = "主角", appearancePrompt = "", wardrobePrompt = ""),
                CharacterAsset(id = "c2", projectId = "p1", name = "乙", roleTag = "主角", appearancePrompt = "", wardrobePrompt = "")
            ),
            characterProfiles = emptyMap(),
            resolvedByShotIndex = emptyMap(),
            priorCarryover = carryover
        ).flatMap { it.issues }
        assertTrue("甲单独重置不应压制乙的红痕丢失告警: $ep2Issues", ep2Issues.any { it.kind == "PHYSICAL_TRACE_LOST" && it.message.contains("乙") })

        val sunburstCfg = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "gpt-image-2.6-sunburst", apiKey = "k")
        val flashCfg = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "agnes-image-2.5-flash", apiKey = "k")
        assertTrue(ProductionCostEstimator.imagePricePerCallCny(sunburstCfg) > ProductionCostEstimator.imagePricePerCallCny(flashCfg))
        assertEquals(0.24, ProductionCostEstimator.imagePricePerCallCny(sunburstCfg), 0.001)
        assertEquals(0.06, ProductionCostEstimator.imagePricePerCallCny(flashCfg), 0.001)

        val koExtra = NovelChapterParser.parsePlainText("[프롤로그]\n시작.\n\n【외전 1】\n계속.\n\n1장 만남\n본문.")
        assertTrue("应识别配对括号与 1장 韩文标题: ${koExtra.chapters.size}", koExtra.chapters.size >= 3)
        val koMismatch = NovelChapterParser.parsePlainText("[제1화)\n내용만 있는 문서.")
        assertEquals("不配对括号不应误判为章节标题", 1, koMismatch.chapters.size)

        val lockPrompt = "双人走廊.${"背景环境修饰".repeat(45)}.Spatial identity lock: keep faces and hair strictly separate.no text"
        val compactedLock = compactPromptForNaturalLanguageCloud(lockPrompt, "agnes-image-2.5-flash", maxChars = 420)
        assertTrue("spatial identity lock 应被作为硬锁保留: $compactedLock", compactedLock.contains("Spatial identity lock"))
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
        val receptiveFrames = listOf(
            V2PacingFrame(
                shotIndex = 1,
                sceneKey = "room",
                characterKey = "林晚",
                dominantCharacterName = "沈砚",
                eyeLine = WebtoonEyeLine.LOOKING_LEFT,
                spatialAnchor = "DOMINANT_LEFT_RECEPTIVE_RIGHT"
            )
        )
        assertTrue("反打受控方不应误报主导站位越轴", ShotPacingAndVarietyAnalyzer.analyzeV2(receptiveFrames).issues.none { it.message.contains("站位锚点") })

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

    @Test
    fun publishConfigMaxSliceBytesAndFallbackPricing_areBackwardCompatible() {
        val compatJson = Json { ignoreUnknownKeys = true }
        val legacy = compatJson.decodeFromString(ComicBookPublishConfig.serializer(), """{"exportWidthPx":800}""")
        assertEquals(0L, legacy.maxSliceBytes)
        val defaultEncoded = compatJson.encodeToString(ComicBookPublishConfig())
        assertFalse("默认值不应写出 maxSliceBytes: $defaultEncoded", defaultEncoded.contains("maxSliceBytes"))
        val limitedEncoded = compatJson.encodeToString(ComicBookPublishConfig(maxSliceBytes = 2_000_000L))
        assertEquals(
            2_000_000L,
            compatJson.decodeFromString(ComicBookPublishConfig.serializer(), limitedEncoded).maxSliceBytes
        )

        val sunburstKeyed = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "gpt-image-2.6-sunburst", apiKey = "k")
        val flashKeyed = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "agnes-image-2.5-flash", apiKey = "k")
        val blankKeyOpenAi = ImageModelConfig(providerType = ImageProviderType.OPENAI_COMPAT, modelName = "gpt-image-2.6-sunburst", apiKey = "")
        val wanxKeyed = ImageModelConfig(providerType = ImageProviderType.DASHSCOPE_WANX_IMG, modelName = "wanx", apiKey = "k")
        assertEquals(0.24, fallbackImageCallCostCny(sunburstKeyed), 0.001)
        assertEquals(0.06, fallbackImageCallCostCny(flashKeyed), 0.001)
        assertEquals(0.15, fallbackImageCallCostCny(blankKeyOpenAi), 0.001)
        assertEquals(0.12, fallbackImageCallCostCny(wanxKeyed), 0.001)
    }

    @Test
    fun smartWhitespaceCutAndPublishPreferencesStore_workAsExpected() {
        val means = FloatArray(100) { 128f }
        val ranges = FloatArray(100) { 160f }
        // Place a pure white gutter at y=68..72 away from targetY=50
        for (y in 68..72) {
            means[y] = 255f
            ranges[y] = 0f
        }
        val cutWhite = ComicLayoutEngine.findSmartWhitespaceCutY(
            rowLumaMeans = means,
            rowLumaRanges = ranges,
            targetY = 50,
            minCutY = 10,
            maxCutY = 90,
            searchWindowPx = 30
        )
        assertTrue("应优先切在纯白留白带 68..72: $cutWhite", cutWhite in 68..72)

        // Place a pure black night gutter at y=35..38
        val nightMeans = FloatArray(100) { 120f }
        val nightRanges = FloatArray(100) { 150f }
        for (y in 35..38) {
            nightMeans[y] = 0f
            nightRanges[y] = 0f
        }
        val cutBlack = ComicLayoutEngine.findSmartWhitespaceCutY(
            rowLumaMeans = nightMeans,
            rowLumaRanges = nightRanges,
            targetY = 50,
            searchWindowPx = 25
        )
        assertTrue("应优先切在纯黑过场带 35..38: $cutBlack", cutBlack in 35..38)

        val dir = tempFolder.newFolder("publish_prefs_test")
        assertEquals(null, ComicPublishPreferencesStore.load(dir, "proj_a"))
        val savedCfg = ComicBookPublishConfig(
            seriesTitle = "临时书名",
            authorName = "画师A",
            publisher = "顶通工作室",
            copyrightNotice = "© 2026",
            customCoverPath = "/tmp/cover.png",
            exportWidthPx = 800,
            maxStripHeightPx = 6144,
            exportFormat = ComicExportFormat.JPEG,
            compressionQuality = 80,
            allowOldImages = true,
            exportPdf = false,
            exportCbz = true,
            includeCoverAndToc = false,
            orderedChapterIds = listOf("ch1", "ch2"),
            maxSliceBytes = 2_000_000L
        )
        ComicPublishPreferencesStore.save(dir, "proj_a", savedCfg)
        val loaded = ComicPublishPreferencesStore.load(dir, "proj_a")!!
        assertEquals("", loaded.seriesTitle)
        assertEquals("", loaded.customCoverPath)
        assertFalse(loaded.allowOldImages)
        assertTrue(loaded.orderedChapterIds.isEmpty())
        assertEquals("画师A", loaded.authorName)
        assertEquals("顶通工作室", loaded.publisher)
        assertEquals(800, loaded.exportWidthPx)
        assertEquals(6144, loaded.maxStripHeightPx)
        assertEquals(ComicExportFormat.JPEG, loaded.exportFormat)
        assertEquals(80, loaded.compressionQuality)
        assertEquals(2_000_000L, loaded.maxSliceBytes)
        assertFalse(loaded.exportPdf)
        assertTrue(loaded.exportCbz)
        assertFalse(loaded.includeCoverAndToc)
    }

    @Test
    fun modelOverrideVisionRubricAndProfileFields_workAsExpected() {
        val sunburst = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            modelName = "gpt-image-2.6-sunburst",
            apiKey = "k",
            quality = "high",
            outputFormat = "png",
            inputFidelity = "high"
        )
        val switchedToFlash = applyPanelModelOverride(sunburst, "agnes-image-2.5-flash")
        assertEquals("agnes-image-2.5-flash", switchedToFlash.modelName)
        assertEquals("", switchedToFlash.quality)
        assertEquals("", switchedToFlash.outputFormat)
        assertEquals("", switchedToFlash.inputFidelity)

        val stayedGpt = applyPanelModelOverride(sunburst, "gpt-image-1.5")
        assertEquals("gpt-image-1.5", stayedGpt.modelName)
        assertEquals("high", stayedGpt.quality)
        assertEquals("png", stayedGpt.outputFormat)
        assertEquals("high", stayedGpt.inputFidelity)

        val parsedVision = NovelAgentClient().parseVisionInspectionResult(
            """
            {
              "passed": false,
              "score": 62,
              "summary": "右手多指且领口画回",
              "issues": ["右手出现6根手指"],
              "defect_boxes": [
                {"label": "右手", "x": 0.6, "y": 0.7, "width": 0.5, "height": 0.25},
                {"label": "bad", "x": 0.2, "y": 0.2, "width": 0.0, "height": 0.2}
              ],
              "rubric_scores": {"anatomy": 45, "identity": 120, "wardrobe": -5}
            }
            """.trimIndent()
        )
        assertFalse(parsedVision.passed)
        assertEquals(62, parsedVision.score)
        assertEquals(1, parsedVision.defectBoxes.size)
        assertEquals("右手", parsedVision.defectBoxes[0].label)
        assertEquals(0.4f, parsedVision.defectBoxes[0].width, 0.001f)
        assertEquals(45, parsedVision.rubricScores["anatomy"])
        assertEquals(100, parsedVision.rubricScores["identity"])
        assertEquals(0, parsedVision.rubricScores["wardrobe"])

        val defaultReportJson = Json.encodeToString(
            ComicPanelQualityReport(panelId = "p0", panelIndex = 0, passed = true, score = 90, summary = "ok")
        )
        assertFalse("默认值不应写出 defectBoxes: $defaultReportJson", defaultReportJson.contains("defectBoxes"))
        assertFalse("默认值不应写出 rubricScores: $defaultReportJson", defaultReportJson.contains("rubricScores"))

        val profile = AgentModelProfile(
            id = "img_sunburst",
            name = "Sunburst",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelName = "gpt-image-2.6-sunburst",
            apiKeyAlias = "sunburst_key",
            imageQuality = "high",
            imageOutputFormat = "webp",
            imageInputFidelity = "high"
        )
        val roundTripped = Json { ignoreUnknownKeys = true }.decodeFromString(
            AgentModelProfile.serializer(),
            Json.encodeToString(AgentModelProfile.serializer(), profile)
        )
        assertEquals("high", roundTripped.imageQuality)
        assertEquals("webp", roundTripped.imageOutputFormat)
        assertEquals("high", roundTripped.imageInputFidelity)
    }

    @Test
    fun tokenUsageDefectCropHintAndKoreanProofreader_workAsExpected() {
        val summed = AgentTokenUsage(promptTokens = Int.MAX_VALUE - 5, completionTokens = -3, totalTokens = 100, reasoningTokens = 12) +
            AgentTokenUsage(promptTokens = 20, completionTokens = 10, totalTokens = 30, reasoningTokens = 8)
        assertEquals(Int.MAX_VALUE, summed.promptTokens)
        assertEquals(10, summed.completionTokens)
        assertEquals(130, summed.totalTokens)
        assertEquals(20, summed.reasoningTokens)

        val emptyReport = ComicPanelQualityReport(panelId = "p0", panelIndex = 0, passed = false, score = 50, summary = "x")
        assertEquals("", emptyReport.primaryDefectCropHint())
        val boxReport = emptyReport.copy(
            defectBoxes = listOf(
                VisionDefectBox(label = "bad", x = Float.NaN, y = 0.2f, width = 0.2f, height = 0.2f),
                VisionDefectBox(label = "zero", x = 0.1f, y = 0.1f, width = 0f, height = 0.2f),
                VisionDefectBox(label = "右手", x = 0.6f, y = 0.7f, width = 0.3f, height = 0.2f)
            )
        )
        assertEquals("右下/右手区域 (x=60%, y=70%)", boxReport.primaryDefectCropHint())
        val dedupReport = emptyReport.copy(defectBoxes = listOf(VisionDefectBox(label = "手部区域", x = 0.05f, y = 0.05f, width = 0.2f, height = 0.2f)))
        assertEquals("左上/手部区域 (x=5%, y=5%)", dedupReport.primaryDefectCropHint())

        val characters = listOf(
            CharacterAsset(id = "c1", projectId = "p", name = "서연", roleTag = "主角", appearancePrompt = "", wardrobePrompt = ""),
            CharacterAsset(id = "c2", projectId = "p", name = "도현", roleTag = "主角", appearancePrompt = "", wardrobePrompt = "")
        )
        val koEp1 = Episode(id = "e1", projectId = "p", episodeNumber = 1, title = "1화", synopsis = "s")
        val koShots = listOf(
            StoryboardShot(id = "s1", episodeId = "e1", projectId = "p", shotIndex = 1, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：오빠, 왜 그래?"),
            StoryboardShot(id = "s2", episodeId = "e1", projectId = "p", shotIndex = 2, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：대표님, 죄송합니다."),
            StoryboardShot(id = "s3", episodeId = "e1", projectId = "p", shotIndex = 3, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：자기 전에 전화해. [신음]"),
            StoryboardShot(id = "s4", episodeId = "e1", projectId = "p", shotIndex = 4, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：이건 정말 내가 그동안 누구에게도 말하지 못했던 아주 긴 비밀이야 정말로"),
            StoryboardShot(id = "s5", episodeId = "e1", projectId = "p", shotIndex = 5, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：이건 정말 내가 그동안 말하지 못했던 비밀이었어"),
            StoryboardShot(id = "s6", episodeId = "e1", projectId = "p", shotIndex = 6, scale = ShotScale.MS, characterIds = listOf("c1", "c2"), visualPrompt = "v", dialogue = "서연：这是一段明显超过二十五个汉字限制的中文长气泡测试句子")
        )
        val koIssues = DialogueProofreader.proofreadChapter(
            episode = koEp1,
            shots = koShots,
            characters = characters,
            characterProfiles = emptyMap(),
            resolvedByShotIndex = emptyMap()
        ).flatMap { it.issues }
        assertTrue("应检出韩文称谓/敬语回退: $koIssues", koIssues.any { it.kind == "KO_HONORIFIC_REGRESSION" })
        assertTrue("应检出韩文括号音效提示: $koIssues", koIssues.any { it.kind == "KO_BRACKETED_SFX_NOTE" && it.shotIndex == 3 })
        assertTrue("纯韩语超 36 字应报 LONG_BUBBLE: $koIssues", koIssues.any { it.kind == "LONG_BUBBLE" && it.shotIndex == 4 })
        assertTrue("纯韩语 26..36 字不应误报 LONG_BUBBLE: $koIssues", koIssues.none { it.kind == "LONG_BUBBLE" && it.shotIndex == 5 })
        assertTrue("纯中文超长气泡仍应报 LONG_BUBBLE: $koIssues", koIssues.any { it.kind == "LONG_BUBBLE" && it.shotIndex == 6 })
    }

    @Test
    fun batch1P0Contracts_safetyTiersRefusalAnchorsAndLedgerByModel() {
        val raw = "nude breasts straddling moaning 全裸酥胸喘息摩挲"
        val t1 = WebtoonCloudSafetyTier.ROMANTIC_TENSION.sanitizeCloudVisualPrompt(raw)
        val t2 = WebtoonCloudSafetyTier.CLASSIC_IMPLIED.sanitizeCloudVisualPrompt(raw)
        val t3 = WebtoonCloudSafetyTier.SILHOUETTE_MIST.sanitizeCloudVisualPrompt(raw)
        assertTrue("三档安全转译应各自区分: t1=$t1 | t2=$t2 | t3=$t3", t1 != t2 && t2 != t3 && t1 != t3)
        assertFalse("不应再粗暴替换为 soft sheets", t1.contains("soft sheets") || t2.contains("soft sheets") || t3.contains("soft sheets"))

        assertTrue(isImageModerationRefusal("policy_violation"))
        assertTrue(isImageModerationRefusal("rejected by safety system: nsfw"))
        assertTrue(isImageModerationRefusal("触发风控敏感内容拦截"))
        assertFalse(isImageModerationRefusal("HTTP 429 rate limit exceeded"))

        val zhLong = "主画面描述。${"环境雨夜光影氛围细节补充".repeat(35)}。角色外貌：银发红瞳。多角色同框身份锁定：甲乙绝不串脸。防穿回：严禁画回西装。无文字。"
        val compacted = compactPromptForNaturalLanguageCloud(zhLong, "agnes-image-2.5-flash", maxChars = 240)
        assertTrue("压缩后不得超预算: len=${compacted.length}", compacted.length <= 240)
        assertTrue("应保留中文硬锁防穿回: $compacted", compacted.contains("防穿回"))
        assertTrue("应保留无文字约束: $compacted", compacted.contains("无文字"))

        val entries = listOf(
            ActualCostLedgerEntry(
                id = "1",
                timestamp = 1L,
                shotId = "s1",
                providerId = "openai_compat",
                providerName = "OpenAI",
                modelName = "gpt-image-2.6-sunburst",
                action = "COMIC_IMAGE",
                amountCny = 0.24,
                outcome = "SUCCEEDED",
                stage = "IMAGE",
                projectId = "p"
            ),
            ActualCostLedgerEntry(
                id = "2",
                timestamp = 2L,
                shotId = "s2",
                providerId = "openai_compat",
                providerName = "OpenAI",
                modelName = "agnes-image-2.5-flash",
                action = "COMIC_IMAGE",
                amountCny = 0.06,
                outcome = "SUCCEEDED",
                stage = "IMAGE",
                projectId = "p"
            )
        )
        val summary = ActualCostLedgerAnalyzer.summarize(entries)
        assertEquals(0.24, summary.byModel["gpt-image-2.6-sunburst"] ?: 0.0, 0.001)
        assertEquals(0.06, summary.byModel["agnes-image-2.5-flash"] ?: 0.0, 0.001)
        val groups = ActualCostLedgerAnalyzer.summarizeByModel(entries)
        assertEquals("gpt-image-2.6-sunburst", groups.first().key)
    }

    @Test
    fun batch2Contracts_refusalToneRefsRemapPoseAndLastChunkCliffhanger() {
        val client = NovelAgentClient()
        val refused = client.parseVisionInspectionResult("I'm sorry, I can't assist with evaluating this sensitive image.")
        assertTrue(refused.reviewError)
        assertEquals(NovelAgentClient.VISION_SAFETY_REFUSAL_SUMMARY, refused.summary)
        val invalid = client.parseVisionInspectionResult("{}")
        assertTrue(invalid.reviewError)
        assertFalse(invalid.summary == NovelAgentClient.VISION_SAFETY_REFUSAL_SUMMARY)

        val panels = listOf(
            ComicPanel(id = "p0", panelIndex = 0, visualPrompt = "v", status = ComicPanelStatus.READY, modelOverride = "agnes-image-2.5-flash"),
            ComicPanel(id = "p1", panelIndex = 1, visualPrompt = "v", status = ComicPanelStatus.READY, modelOverride = "gpt-image-2.6-sunburst"),
            ComicPanel(id = "p2", panelIndex = 2, visualPrompt = "v", status = ComicPanelStatus.PENDING, modelOverride = "gpt-image-2.6-sunburst")
        )
        assertEquals(1, ComicToneHarmonizer.selectBestReferencePanelIndex(panels, fallbackIndex = 0))

        val bindings = listOf(
            ComicImageBinding("/s.png", "style", ComicReferenceKind.STYLE),
            ComicImageBinding("/c1.png", "c1", ComicReferenceKind.CHARACTER),
            ComicImageBinding("/c2.png", "c2", ComicReferenceKind.CHARACTER),
            ComicImageBinding("/c3.png", "c3", ComicReferenceKind.CHARACTER),
            ComicImageBinding("/prev.png", "prev", ComicReferenceKind.PREVIOUS),
            ComicImageBinding("/sc.png", "sc", ComicReferenceKind.SCENE)
        )
        val flashLimited = applyModelAwareReferenceLimit(bindings, "agnes-image-2.5-flash", configuredLimit = 6)
        assertEquals(4, flashLimited.size)
        val sunburstLimited = applyModelAwareReferenceLimit(bindings, "gpt-image-2.6-sunburst", configuredLimit = 6)
        assertEquals(6, sunburstLimited.size)

        val remapped = remapReferenceIndicesInPrompt(
            prompt = "第1张图用于风格，第3张图用于角色B，gpt-image[2] and image[3]",
            originalPaths = listOf("/a.png", "/a.png", "/b.png"),
            effectivePaths = listOf("/a.png", "/b.png")
        )
        assertTrue("第3张图应重排为第2张图: $remapped", remapped.contains("第2张图用于角色B"))
        assertTrue("image[3] 应重排为 image[2]: $remapped", remapped.contains("image[2]"))
        assertTrue("不应误改 gpt-image[2]: $remapped", remapped.contains("gpt-image[2]"))

        val pose = WebtoonPoseTemplate(
            id = "pt1",
            name = "墙角压迫",
            imagePath = "/pose.png",
            posePromptZh = "单手撑墙俯身逼近",
            posePromptEn = "leaning close with one hand pinned against wall",
            occlusionHint = "前景虚化肩线"
        )
        val poseDirective = pose.formatCloudPoseDirective()
        assertTrue(poseDirective.contains("单手撑墙"))
        assertTrue(poseDirective.contains("leaning close"))
        assertTrue(poseDirective.contains("前景虚化肩线"))

        val midMsg = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "t",
            chapterText = "正文",
            artStyle = com.huangguo.drama.comic.ComicArtStyle.MANHWA_PAINTED,
            format = ComicFormat.WEBTOON_STRIP,
            characters = emptyList(),
            scenes = emptyList(),
            targetPanelCount = 12,
            chunkAllocation = true,
            isLastChunk = false
        ).joinToString("\n") { it.content.orEmpty() }
        val lastMsg = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "t",
            chapterText = "正文",
            artStyle = com.huangguo.drama.comic.ComicArtStyle.MANHWA_PAINTED,
            format = ComicFormat.WEBTOON_STRIP,
            characters = emptyList(),
            scenes = emptyList(),
            targetPanelCount = 12,
            chunkAllocation = true,
            isLastChunk = true
        ).joinToString("\n") { it.content.orEmpty() }
        assertTrue("最后一批应启用付费卡点指引", lastMsg.contains("付费卡点") && !midMsg.contains("付费卡点"))
    }

    @Test
    fun batch2Integration_slowMotionAndRewritePreserveAllSevenWardrobeAndV2Fields() {
        val rewriter = com.huangguo.drama.data.remote.SingleShotAiRewriter()
        val shot = com.huangguo.drama.domain.model.StoryboardShot(
            id = "s1",
            projectId = "p",
            episodeId = "e1",
            shotIndex = 3,
            scale = com.huangguo.drama.domain.model.ShotScale.MS,
            visualPrompt = "她靠在窗边，外衣半褪",
            dialogue = "别走…",
            emotionMood = "羞涩",
            characterIds = listOf("c1")
        )
        val ctx = com.huangguo.drama.data.remote.ShotRewriteContext(
            projectTitle = "t",
            episodeTitle = "ep1",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            characterNotes = "",
            wardrobeState = WardrobeDishevelment.INNERWEAR_HALF_OFF,
            microExpression = WebtoonMicroExpression.SWEAT_FLUSHED_BREATH
        )
        val raw = """
            {"visualPrompt":"近距离特写","dialogue":"嗯…","wardrobeState":"FULLY_UNDRESSED_DRAPED",
             "povMode":"FIRST_PERSON_SUBJECTIVE","actionBeat":"PEAK","eyeLine":"AVERTED_SHY","detailInsertFocus":"HANDS_WRIST_GRIP"}
        """.trimIndent()
        val proposal = rewriter.parseRewriteResponse(
            rawContent = raw,
            fallbackShot = shot,
            fallbackContext = ctx,
            targetModelName = "agnes-image-2.5-flash",
            cloudSafetyTier = WebtoonCloudSafetyTier.ROMANTIC_TENSION
        ).getOrThrow()
        assertEquals(WardrobeDishevelment.FULLY_UNDRESSED_DRAPED, proposal.wardrobeState)
        assertEquals(WebtoonMicroExpression.SWEAT_FLUSHED_BREATH, proposal.microExpression)
        assertEquals(DetailInsertFocus.HANDS_WRIST_GRIP, proposal.detailInsertFocus)
        assertEquals(com.huangguo.drama.data.ShotPovMode.FIRST_PERSON_SUBJECTIVE, proposal.povMode)

        // Trailing lambda binds to budgetGate now (last parameter)
        val modelCtx = com.huangguo.drama.data.remote.SingleShotAiRewriter.parseSlowMotionExpansionResponse(
            rawContent = """{"beats":[{"visualPrompt":"v1","wardrobeState":"DISHEVELED_FLUSHED"},{"visualPrompt":"v2","wardrobeState":"HEAVY_TENSION"}],"rationale":"ok"}""",
            fallbackShot = shot,
            targetBeatCount = 3,
            fallbackContext = ctx
        ).getOrThrow()
        assertEquals(WardrobeDishevelment.DISHEVELED_FLUSHED, modelCtx.beats[0].wardrobeState)
        assertEquals(WardrobeDishevelment.HEAVY_TENSION, modelCtx.beats[1].wardrobeState)

        val fallbackSlow = kotlinx.coroutines.runBlocking {
            rewriter.expandShotToSlowMotionBeats(
                config = com.huangguo.drama.domain.model.LlmModelConfig(),
                context = ctx,
                beatCount = 4
            ).getOrThrow()
        }
        assertTrue(fallbackSlow.beats.isNotEmpty())
        assertTrue(fallbackSlow.beats.all { it.wardrobeState.ordinal >= WardrobeDishevelment.INNERWEAR_HALF_OFF.ordinal })
        assertTrue(fallbackSlow.beats.none { it.sfxText == "哈啊…" })
    }

    @Test
    fun batch2Integration_chunkSharesSumToTotalAndRespectQuoteBoundaries() {
        val dialogue = "“第一段很长的对白" + "啊".repeat(250) + "”"
        val text = (1..12).joinToString("\n\n") { idx ->
            if (idx % 4 == 0) dialogue else "第${idx}段日常过渡。" + "路边行人匆匆回家，夜色平静。".repeat(45)
        }
        val chunks = ComicScriptAdapter.planCommercialLongChapterChunks(text, requestedTotalPanels = 60)
        assertTrue(chunks.size >= 3)
        assertEquals(60, chunks.sumOf { it.second })
        assertTrue(chunks.all { it.second >= 1 })

        assertEquals(4, modelAwareReferenceLimit(10, "agnes-image-2.5-flash"))
        assertEquals(10, modelAwareReferenceLimit(10, "gpt-image-2.6-sunburst"))

        val cards = listOf(
            WebtoonRelationshipCard(
                projectId = "p",
                characterAName = "林夏",
                characterBName = "江叙",
                intimacyStage = RelationshipIntimacyStage.DEEP_ENTANGLEMENT,
                powerDynamic = RelationshipPowerDynamic.A_DOMINANT
            )
        )
        val directives = formatRelationshipVisualDirectives(cards, listOf("林夏", "江叙"))
        assertTrue(directives.contains("关系站位(林夏×江叙)"))
        assertTrue(formatRelationshipVisualDirectives(cards, listOf("林夏")).isEmpty())
        val aliases = mapOf("林夏" to listOf("小夏", "林总"), "林秋" to listOf("林总"))
        assertEquals(directives, formatRelationshipVisualDirectives(cards, listOf("小夏", "江叙"), aliases))
        assertTrue(formatRelationshipVisualDirectives(cards, listOf("林总", "江叙"), aliases).isEmpty())
        assertTrue(formatRelationshipVisualDirectives(cards, listOf("小夏", "江叙"),
            aliases + ("小夏" to emptyList<String>())).isEmpty())
    }

    @Test
    fun batch1AuditP0_rawTierAgnesRewriterAndVisionSafetyRefusalFlag() {
        val raw = "nude breasts straddling moaning 全裸酥胸喘息摩挲"
        assertEquals(raw, WebtoonCloudSafetyTier.RAW_UNCENSORED.sanitizeCloudVisualPrompt(raw))

        val shot = StoryboardShot(
            id = "s-agnes",
            episodeId = "e1",
            projectId = "p1",
            shotIndex = 0,
            scale = ShotScale.CU,
            visualPrompt = "两人贴近低吻",
            dialogue = ""
        )
        val ctx = com.huangguo.drama.data.remote.ShotRewriteContext(
            projectTitle = "测试",
            episodeTitle = "ep1",
            previousShot = null,
            currentShot = shot,
            nextShot = null,
            characterNotes = ""
        )
        val agnesPrompt = com.huangguo.drama.data.remote.SingleShotAiRewriter.buildRewritePrompt(
            context = ctx,
            preset = com.huangguo.drama.data.remote.ShotRewritePreset.TOPTOON_TENSION,
            targetModelName = "agnes-image-2.5-flash",
            cloudSafetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST
        )
        val agnesSlow = com.huangguo.drama.data.remote.SingleShotAiRewriter.buildSlowMotionExpandPrompt(
            context = ctx,
            beatCount = 3,
            targetModelName = "agnes-image-2.5-flash",
            cloudSafetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST
        )
        val sunburstPrompt = com.huangguo.drama.data.remote.SingleShotAiRewriter.buildRewritePrompt(
            context = ctx,
            preset = com.huangguo.drama.data.remote.ShotRewritePreset.TOPTOON_TENSION,
            targetModelName = "gpt-image-2.6-sunburst",
            cloudSafetyTier = WebtoonCloudSafetyTier.SILHOUETTE_MIST
        )
        assertFalse(agnesPrompt.contains("安全视觉转译档位"))
        assertFalse(agnesSlow.contains("云端视觉安全档位"))
        assertTrue(sunburstPrompt.contains("安全视觉转译档位"))

        val client = NovelAgentClient()
        assertTrue(client.parseVisionInspectionResult("I'm sorry, I can't assist with evaluating this sensitive image.").safetyRefusal)
        assertFalse(client.parseVisionInspectionResult("{}").safetyRefusal)
    }
}
