package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.SceneAsset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class ComicScriptAdapterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val sampleCharacters = listOf(
        CharacterAsset(
            id = "char_shen",
            projectId = "proj_1",
            name = "沈砚",
            roleTag = "男主",
            appearancePrompt = "剑眉星目，黑发微湿，眼神冷峻",
            wardrobePrompt = "玄色长风衣，立领银扣"
        ),
        CharacterAsset(
            id = "char_lin",
            projectId = "proj_1",
            name = "林晚",
            roleTag = "女主",
            appearancePrompt = "长发披肩，眸光清澈坚毅",
            wardrobePrompt = "米白色羊绒大衣，手持复古怀表"
        )
    )

    private val sampleScenes = listOf(
        SceneAsset(
            id = "scene_tower",
            projectId = "proj_1",
            name = "雨夜天穹大厦",
            environmentPrompt = "倾盆暴雨中的赛博摩天楼天台，积水倒映霓虹",
            lightingStyle = "冷青霓虹与暖金路灯强对比"
        )
    )

    @Test
    fun remoteOverflowAndLengthFinishCannotBecomeCompletedChapters() = runTest {
        val panel = """{"visual_prompt":"雨巷"}"""
        val bubbles = List(5) { """{"text":"台词$it"}""" }.joinToString(",")
        val responses = listOf(
            AgentLlmTurnResult("""{"panels":[${List(81) { panel }.joinToString(",")}]}"""),
            AgentLlmTurnResult("""{"panels":[{"visual_prompt":"巷口","bubbles":[$bubbles]}]}"""),
            AgentLlmTurnResult("""{"panels":[$panel]}""", finishReason = "length")
        )
        val profile = AgentModelProfile("p", "Mock", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid/v1", "mock", "mock")
        var requests = 0
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>) = responses[requests++]
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected review")
        }
        val pipeline = ComicGenerationPipeline(ComicBookStore(tempFolder.root), llmBackend = backend,
            panelImageGenerator = { _, _, _, _ -> error("unexpected drawing") })
        for ((i, reason) in listOf("81 格", "5 个气泡", "截断").withIndex()) {
            val error = runCatching { pipeline.adaptChapter("p", "c$i", "雨巷", "路灯亮起。", llmProfile = profile, apiKey = "mock") }.exceptionOrNull()
            assertTrue(error.toString(), reason in error?.message.orEmpty())
        }
        assertEquals(3, requests)
        val illustration = ComicScriptAdapter.parseComicChapterFromLlmJson(responses[1].content, "p", "ch", "雨", ComicFormat.ILLUSTRATION_PAGE)
        assertEquals(5, illustration.panels.single().bubbles.size)
    }

    @Test
    fun illustratedPagesUseSeparateDirectionsAndPreserveLongSpeech() {
        val format = ComicFormat.ILLUSTRATION_PAGE
        val speech = "夜雨落在石阶上。".repeat(40)
        val source = "山门静悄悄。沈清月推开木门。沈清月说：“$speech”灯火熄灭。"
        val messages = ComicScriptAdapter.buildComicScriptMessages("雨夜", source, format = format, targetPanelCount = 4)
        val prompt = messages.first().content.orEmpty()
        assertTrue(prompt.contains("本段安排 4 页"))
        assertTrue(prompt.contains("单一场景") && prompt.contains("不编造悬念"))
        assertFalse(prompt.contains("章末悬念钩子"))
        val result = ComicScriptAdapter.buildFallbackComicChapter("p", "ch", "雨夜", source, format, targetPanelCount = 4)
        assertEquals(4, result.pages.size)
        assertTrue(result.panels.all { it.aspect == ComicPanelAspect.PORTRAIT_2_3 })
        assertTrue(result.panels[1].cameraAngle.contains("关键动作"))
        assertTrue(result.panels.flatMap { it.bubbles }.any { it.text == speech })
        assertTrue(result.panels.all { it.sourceRange?.matchedText == true })
        val hold = ComicScriptAdapter.buildFallbackComicChapter("p", "hold", "雨夜", "门开了。", format, targetPanelCount = 4)
        assertTrue(hold.panels.drop(1).all { it.bubbles.isEmpty() && !it.visualPrompt.contains("悬念") })
    }
    @Test
    fun repeatedSceneryUsesConcreteFramingWithoutChangingDialogueOrDistinctShots() {
        val response = """{"panels":[
            {"visual_prompt":"#9 秋日森林小路","scene":"秋林"},
            {"visual_prompt":"#10 秋日森林小路。","scene":"秋林","bubbles":[{"text":"别回头"}]},
            {"visual_prompt":"林晚转身","characters":["林晚"],"camera_angle":"过肩中景"},
            {"visual_prompt":"林晚转身","characters":["林晚"],"camera_angle":"眼神特写"}
        ]}"""
        for (format in listOf(ComicFormat.MANGA_PAGE, ComicFormat.WEBTOON_STRIP)) {
            val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(response, "p", "ch", "秋林", format)
            val (first, second, third, fourth) = chapter.panels
            val prompt = chapter.artStyle.compilePanelPrompt(second)
            assertNotEquals(first.cameraAngle, second.cameraAngle)
            assertTrue(prompt.contains("秋日森林小路") && prompt.contains("前景细节"))
            assertEquals("别回头", second.bubbles.single().text)
            assertFalse(prompt.contains("别回头"))
            assertEquals("过肩中景", third.cameraAngle)
            assertEquals("眼神特写", fourth.cameraAngle)
        }
    }

    @Test
    fun offlinePaddingKeepsLastBeatWithoutInventingCaptions() {
        val chapter = ComicScriptAdapter.adaptChapterOffline("p", "ch", "秋林", "晨光初现。\n林晚走入秋林。",
            characters = sampleCharacters, targetPanelCount = 6)
        val holds = chapter.panels.drop(2)
        assertEquals(4, holds.size)
        assertTrue(holds.all { it.bubbles.isEmpty() && it.visualPrompt.contains("林晚走入秋林") })
        assertTrue(holds.zipWithNext().all { (a, b) -> a.cameraAngle != b.cameraAngle })
    }

    @Test
    fun longModelDialogueIsNotSilentlyTruncated() {
        val dialogue = "保留原文对白与标点。".repeat(12)
        val response = """{"panels":[{"visual_prompt":"雨夜","bubbles":[{"text":"$dialogue"}]}]}"""
        val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(response, "project", "chapter", "开篇")
        assertEquals(dialogue, chapter.panels.first().bubbles.first().text)
    }

    @Test
    fun unmatchedSceneAndShortCharacterNameAreNotInjected() {
        val character = CharacterAsset(id = "c", projectId = "p", name = "天", roleTag = "", appearancePrompt = "", wardrobePrompt = "")
        val scene = SceneAsset(id = "s", projectId = "p", name = "宫殿", environmentPrompt = "")
        val chapter = ComicScriptAdapter.buildFallbackComicChapter(
            projectId = "p", chapterId = "ch", chapterTitle = "开篇", chapterText = "天色已晚，雨落在空旷的街头。",
            characters = listOf(character), scenes = listOf(scene)
        )
        assertTrue(chapter.panels.all { it.characterNames.isEmpty() && it.sceneName.isEmpty() })
    }

    @Test
    fun buildComicScriptMessages_includesStyleFormatAssetsAndNoTextRule() {
        val messages = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "第一章 雨夜重逢",
            chapterText = "雨夜天穹大厦天台，沈砚转身看着林晚。",
            artStyle = ComicArtStyle.GUOFENG_INK,
            format = ComicFormat.MANGA_PAGE,
            characters = sampleCharacters,
            scenes = sampleScenes
        )

        assertEquals(2, messages.size)
        assertEquals("system", messages[0].role)
        assertEquals("user", messages[1].role)

        val systemText = messages[0].content.orEmpty()
        assertTrue(systemText.contains("visual_prompt"))
        assertTrue(systemText.contains("绝不能包含"))
        assertTrue(systemText.contains("12–20"))

        val userText = messages[1].content.orEmpty()
        assertTrue(userText.contains("沈砚"))
        assertTrue(userText.contains("林晚"))
        assertTrue(userText.contains("雨夜天穹大厦"))
        assertTrue(userText.contains("GUOFENG_INK"))
        assertTrue(userText.contains("MANGA_PAGE"))
    }

    @Test
    fun parseComicChapterFromLlmJson_parsesStandardJsonCorrectly() {
        val json = """
            {
              "chapter_title": "雨夜暗涌",
              "panels": [
                {
                  "aspect": "WIDE_16_9",
                  "camera_angle": "广角俯拍全景",
                  "visual_prompt": "暴雨倾盆的摩天楼天台，冷青霓虹照亮湿滑地面，纯画面无文字",
                  "safe_zone_hint": "顶部居中留白",
                  "characters": ["沈砚"],
                  "scene": "雨夜天穹大厦",
                  "bubbles": [
                    {
                      "speaker": "",
                      "text": "午夜十二点，雨势未歇。",
                      "type": "NARRATION",
                      "anchor": "TOP_CENTER"
                    }
                  ]
                },
                {
                  "aspect": "PORTRAIT_3_4",
                  "camera_angle": "低角度仰拍近景",
                  "visual_prompt": "沈砚身穿玄色风衣回眸凝视，雨滴顺着发梢滑落，强烈戏剧光影",
                  "safe_zone_hint": "右上角留白",
                  "characters": ["沈砚", "林晚"],
                  "scene": "雨夜天穹大厦",
                  "bubbles": [
                    {
                      "speaker": "沈砚",
                      "text": "你终于来了。",
                      "type": "SPEECH",
                      "anchor": "TOP_RIGHT"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(
            rawText = json,
            projectId = "proj_1",
            chapterId = "ch_01",
            chapterTitle = "默认标题",
            format = ComicFormat.WEBTOON_STRIP,
            artStyle = ComicArtStyle.MANHWA_PAINTED
        )

        assertEquals("ch_01", chapter.id)
        assertEquals("雨夜暗涌", chapter.title)
        assertEquals(ComicFormat.WEBTOON_STRIP, chapter.format)
        assertEquals(ComicArtStyle.MANHWA_PAINTED, chapter.artStyle)
        assertEquals(2, chapter.panels.size)

        val p0 = chapter.panels[0]
        assertEquals(ComicPanelAspect.WIDE_16_9, p0.aspect)
        assertEquals("广角俯拍全景", p0.cameraAngle)
        assertEquals(listOf("沈砚"), p0.characterNames)
        assertEquals("雨夜天穹大厦", p0.sceneName)
        assertEquals(1, p0.bubbles.size)
        assertEquals(ComicBubbleType.NARRATION, p0.bubbles[0].type)
        assertEquals(ComicBubbleAnchor.TOP_CENTER, p0.bubbles[0].anchor)

        val p1 = chapter.panels[1]
        assertEquals(ComicPanelAspect.PORTRAIT_3_4, p1.aspect)
        assertEquals("沈砚", p1.bubbles[0].speaker)
        assertEquals("你终于来了。", p1.bubbles[0].text)
        assertEquals(ComicBubbleType.SPEECH, p1.bubbles[0].type)

        // 条漫每格一页
        assertEquals(2, chapter.pages.size)
        assertTrue(chapter.pages.all { it.layoutTemplate == ComicPageLayoutTemplate.STRIP_VERTICAL })
    }

    @Test
    fun parseComicChapterFromLlmJson_stripsMarkdownFenceAndHandlesUnknownEnums() {
        val rawOutput = """
            <think>先构思分镜结构，包含大括号 {dummy} 也不应干扰提取。</think>
            好的，以下是为您编排的漫画脚本：
            ```json
            {
              "title": "惊变",
              "panels": [
                {
                  "aspect": "ULTRA_UNKNOWN_RATIO",
                  "cameraAngle": "斜角特写",
                  "visualPrompt": "金属怀表跌落水洼，霓虹倒影碎裂，无任何文字",
                  "characters": "沈砚、林晚",
                  "scene": "雨夜天穹大厦",
                  "bubbles": [
                    {
                      "speaker": "林晚",
                      "text": "小心身后！",
                      "type": "ANGRY_SCREAM_UNKNOWN",
                      "anchor": "SOMEWHERE_INVALID"
                    },
                    {
                      "speaker": "",
                      "text": "   ",
                      "type": "SPEECH",
                      "anchor": "TOP_LEFT"
                    },
                    {
                      "speaker": "",
                      "text": "轰！",
                      "type": "拟声词",
                      "anchor": "左下"
                    }
                  ]
                },
                {
                  "aspect": "16:9",
                  "visual_prompt": "闪电划破夜空，天台边缘人影矗立",
                  "bubbles": [
                    {
                      "speaker": "沈砚",
                      "text": "一切才刚刚开始。",
                      "type": "INNER_THOUGHT",
                      "anchor": "tr"
                    }
                  ]
                }
              ]
            }
            ```
            祝创作顺利！
        """.trimIndent()

        val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(
            rawText = rawOutput,
            projectId = "proj_1",
            chapterId = "ch_02",
            chapterTitle = "备选标题",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.BW_MANGA_TONE
        )

        assertEquals("惊变", chapter.title)
        assertEquals(2, chapter.panels.size)

        val p0 = chapter.panels[0]
        assertEquals(ComicPanelAspect.STANDARD_4_3, p0.aspect)
        assertEquals("斜角特写", p0.cameraAngle)
        assertEquals(listOf("沈砚", "林晚"), p0.characterNames)
        assertEquals(2, p0.bubbles.size)
        assertEquals(ComicBubbleType.SHOUT, p0.bubbles[0].type)
        assertEquals(ComicBubbleAnchor.TOP_LEFT, p0.bubbles[0].anchor)
        assertEquals(ComicBubbleType.SFX, p0.bubbles[1].type)
        assertEquals(ComicBubbleAnchor.BOTTOM_LEFT, p0.bubbles[1].anchor)

        val p1 = chapter.panels[1]
        assertEquals(ComicPanelAspect.WIDE_16_9, p1.aspect)
        assertEquals(ComicBubbleType.THOUGHT, p1.bubbles[0].type)
        assertEquals(ComicBubbleAnchor.TOP_RIGHT, p1.bubbles[0].anchor)
    }

    @Test
    fun offlineAdaptationPreservesWhispersAndThoughts() {
        val chapter = ComicScriptAdapter.buildFallbackComicChapter(
            projectId = "proj_local",
            chapterId = "ch_whisper",
            chapterTitle = "耳语",
            chapterText = "沈砚低声说道：“别惊动他们。”\n\n林晚心里暗想：“必须保持安静。”",
            format = ComicFormat.WEBTOON_STRIP,
            artStyle = ComicArtStyle.ANIME_CEL,
            characters = sampleCharacters,
            scenes = sampleScenes
        )
        val bubbles = chapter.panels.flatMap { it.bubbles }
        assertTrue(bubbles.any { it.text == "别惊动他们。" && it.type == ComicBubbleType.WHISPER })
        assertTrue(bubbles.any { it.text == "必须保持安静。" && it.type == ComicBubbleType.THOUGHT })
        assertTrue(ComicScriptAdapter.buildComicScriptMessages(
            "耳语", "原文", ComicArtStyle.ANIME_CEL, ComicFormat.WEBTOON_STRIP,
            sampleCharacters, sampleScenes
        ).first().content.orEmpty().contains("WHISPER"))
    }

    @Test
    fun buildFallbackComicChapter_extractsChineseAndEnglishQuotesAndNarration() {
        val novelText = """
            暴雨砸在雨夜天穹大厦的玻璃幕墙上，霓虹在积水中碎成一片冷光。

            沈砚缓步走上天台，冷声道：“你明知道今晚是个陷阱，为什么还要来？”

            林晚攥紧怀表，抬起头回应：「因为只有在这里，才能拿到真正的账本。」

            远处突然传来一阵急促的脚步声，铁门被狠狠撞开。

            一名黑衣人怒吼道："Stop right there! Drop the watch!"

            沈砚心想：“果然冲着怀表来的，必须先掩护林晚撤离。”

            雷声轰隆炸响，天台边缘的雨幕在闪电中亮如白昼。
        """.trimIndent()

        val chapter = ComicScriptAdapter.buildFallbackComicChapter(
            projectId = "proj_local",
            chapterId = "ch_local_1",
            chapterTitle = "暴雨天台",
            chapterText = novelText,
            format = ComicFormat.WEBTOON_STRIP,
            artStyle = ComicArtStyle.ANIME_CEL,
            characters = sampleCharacters,
            scenes = sampleScenes
        )

        assertTrue("降级拆格数应在 6..12 之间，实际=${chapter.panels.size}", chapter.panels.size in 6..12)
        val allBubbles = chapter.panels.flatMap { it.bubbles }

        assertTrue(allBubbles.any { it.text.contains("你明知道今晚是个陷阱") && it.speaker == "沈砚" })
        assertTrue(allBubbles.any { it.text.contains("才能拿到真正的账本") && it.speaker == "林晚" })
        assertTrue(allBubbles.any { it.text.contains("Stop right there!") && it.type == ComicBubbleType.SHOUT })
        assertTrue(allBubbles.any { it.text.contains("果然冲着怀表来的") && it.type == ComicBubbleType.THOUGHT })
        assertTrue(allBubbles.any { it.type == ComicBubbleType.NARRATION })
        assertEquals(4, ComicScriptAdapter.evaluateDialogueCoverage(novelText, chapter).coveredDialogues)

        chapter.panels.forEach { panel ->
            assertFalse("visualPrompt 不应包含对白原句", panel.visualPrompt.contains("Stop right there!"))
            assertFalse("visualPrompt 不应包含对白原句", panel.visualPrompt.contains("你明知道今晚是个陷阱"))
        }
    }

    @Test
    fun autoAssignPages_assignsDiverseTemplatesForMangaAndStripsForWebtoon() {
        val dummyPanels = (0 until 15).map { idx ->
            ComicPanel(
                id = "p_${idx + 1}",
                panelIndex = idx,
                aspect = ComicPanelAspect.STANDARD_4_3,
                visualPrompt = "画面 $idx",
                safeZoneHint = "顶部留白",
                cameraAngle = "中景",
                characterNames = emptyList(),
                sceneName = "场景",
                bubbles = emptyList(),
                status = ComicPanelStatus.PENDING,
                imagePath = "",
                revision = 1
            )
        }

        val webtoonPages = ComicScriptAdapter.autoAssignPages(dummyPanels, ComicFormat.WEBTOON_STRIP)
        assertEquals(15, webtoonPages.size)
        assertTrue(webtoonPages.all { it.layoutTemplate == ComicPageLayoutTemplate.STRIP_VERTICAL && it.panelIds.size == 1 })
        assertEquals(dummyPanels.map { it.id }, webtoonPages.flatMap { it.panelIds })

        val mangaPages = ComicScriptAdapter.autoAssignPages(dummyPanels, ComicFormat.MANGA_PAGE)
        assertTrue("页漫应合并为多格分页", mangaPages.size in 3..5)
        assertEquals(dummyPanels.map { it.id }, mangaPages.flatMap { it.panelIds })
        assertTrue("不应出现单格孤页", mangaPages.all { it.panelIds.size >= 2 })

        val distinctTemplates = mangaPages.map { it.layoutTemplate }.toSet()
        assertTrue("页漫应使用多种不同排版模板，实际=$distinctTemplates", distinctTemplates.size >= 3)

        val twoPanelEnding = ComicScriptAdapter.autoAssignPages(
            dummyPanels.take(2), ComicFormat.MANGA_PAGE
        ).single()
        assertEquals(ComicPageLayoutTemplate.SPLIT_2, twoPanelEnding.layoutTemplate)
        assertEquals(2, twoPanelEnding.panelIds.size)
        for (count in 1..dummyPanels.size) {
            val pages = ComicScriptAdapter.autoAssignPages(dummyPanels.take(count), ComicFormat.MANGA_PAGE)
            assertTrue("分页存在空槽：$count 格", pages.all { it.layoutTemplate.panelCount == it.panelIds.size })
        }
        val chapter = ComicChapter("ch", "p", 1, "结尾", format = ComicFormat.MANGA_PAGE, panels = dummyPanels.take(2))
        assertEquals(chapter.checkedPages(), chapter.readingPages())
        val saved = twoPanelEnding.copy(layoutTemplate = ComicPageLayoutTemplate.HERO_TOP_3)
        assertEquals(saved, chapter.copy(pages = listOf(saved)).readingPages().single())

        for (i in 1 until mangaPages.size) {
            assertNotEquals(
                "相邻页模板不应千篇一律重复 (page ${i - 1} & $i)",
                mangaPages[i - 1].layoutTemplate,
                mangaPages[i].layoutTemplate
            )
        }
    }

    @Test
    fun pipeline_fullLifecycle_adaptRenderResumeAndRegenerateSinglePanel() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val generationCalls = AtomicInteger(0)
        val receivedRefs = mutableListOf<List<String>>()
        val receivedPrompts = mutableListOf<String>()

        val fakeLlm = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult {
                return AgentLlmTurnResult(
                    content = """
                        ```json
                        {
                          "chapter_title": "初遇风雪",
                          "panels": [
                            {
                              "aspect": "WIDE_16_9",
                              "camera_angle": "远景俯拍",
                              "visual_prompt": "风雪古街全景，灯笼微光摇曳",
                              "safe_zone_hint": "顶部留白",
                              "characters": ["沈砚"],
                              "scene": "雨夜天穹大厦",
                              "bubbles": [{"speaker": "", "text": "大雪封城。", "type": "NARRATION", "anchor": "TOP_LEFT"}]
                            },
                            {
                              "aspect": "PORTRAIT_3_4",
                              "camera_angle": "中景对峙",
                              "visual_prompt": "沈砚与林晚在风雪中对视，衣袂翻飞",
                              "safe_zone_hint": "右上角留白",
                              "characters": ["沈砚", "林晚"],
                              "scene": "雨夜天穹大厦",
                              "bubbles": [{"speaker": "林晚", "text": "好久不见。", "type": "SPEECH", "anchor": "TOP_RIGHT"}]
                            }
                          ]
                        }
                        ```
                    """.trimIndent()
                )
            }

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(true, 95, "ok")
        }

        val fakeGenerator: ComicPanelImageGenerator = { panel, _, refs, outputFile ->
            generationCalls.incrementAndGet()
            receivedRefs.add(refs)
            receivedPrompts.add(panel.visualPrompt)
            outputFile.parentFile?.mkdirs()
            writeComicTestPng(outputFile, panel.revision)
            Result.success(outputFile)
        }

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = fakeLlm,
            panelImageGenerator = fakeGenerator
        )

        val profile = AgentModelProfile(
            id = "test_llm",
            name = "Test LLM",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://example.invalid/v1",
            modelName = "gpt-test",
            apiKeyAlias = "test_alias"
        )

        // Step 1: adaptChapter (LLM 路径 + 落盘)
        val adapted = pipeline.adaptChapter(
            projectId = "proj_pipe",
            chapterId = "ch_pipe_1",
            chapterTitle = "第一章",
            chapterText = "风雪夜，沈砚与林晚重逢。",
            artStyle = ComicArtStyle.MANHWA_PAINTED,
            format = ComicFormat.WEBTOON_STRIP,
            characters = sampleCharacters,
            scenes = sampleScenes,
            llmProfile = profile,
            apiKey = "sk-test-key"
        )

        assertEquals("初遇风雪", adapted.title)
        assertEquals(2, adapted.panels.size)
        assertTrue(store.loadChapter("proj_pipe", "ch_pipe_1") != null)

        // Step 2: renderChapterPanels (逐格出图 + 进度回调 + 参考图注入)
        val progressSteps = mutableListOf<Pair<Int, Int>>()
        val shenPortrait = writeComicTestPng(tempFolder.newFile("shen.png"))
        val linPortrait = writeComicTestPng(tempFolder.newFile("lin.png"), 2)
        val portraitMap = mapOf(
            "沈砚" to shenPortrait.absolutePath,
            "林晚" to linPortrait.absolutePath
        )
        val rendered = pipeline.renderChapterPanels(
            projectId = "proj_pipe",
            chapterId = "ch_pipe_1",
            characterPortraitMap = portraitMap,
            onProgress = { done, total, _ -> progressSteps.add(done to total) },
            maxConcurrency = 1
        )

        assertEquals(2, generationCalls.get())
        assertEquals(listOf(1 to 2, 2 to 2), progressSteps)
        assertTrue(rendered.panels.all { it.status == ComicPanelStatus.READY && File(it.imagePath).exists() })
        assertEquals(listOf(shenPortrait.absolutePath), receivedRefs[0])
        assertEquals(listOf(shenPortrait.absolutePath, linPortrait.absolutePath), receivedRefs[1])

        // Step 3: 断点续跑校验 —— 再次调用 renderChapterPanels 应跳过全部已 READY 且文件存在的格
        val resumed = pipeline.renderChapterPanels(
            projectId = "proj_pipe",
            chapterId = "ch_pipe_1",
            characterPortraitMap = portraitMap
        )
        assertEquals("已 READY 且文件存在的格不应重复出图", 2, generationCalls.get())
        assertEquals(rendered.panels.map { it.imagePath }, resumed.panels.map { it.imagePath })

        // Step 4: regenerateSinglePanel —— 单格重绘，递增 revision 并应用 promptOverride
        val targetPanelId = rendered.panels[1].id
        val oldImagePath = rendered.panels[1].imagePath
        val regenerated = pipeline.regenerateSinglePanel(
            projectId = "proj_pipe",
            chapterId = "ch_pipe_1",
            panelId = targetPanelId,
            promptOverride = "暴风雪中的特写双人剪影，冷暖逆光爆发",
            characterPortraitMap = portraitMap
        )

        assertEquals(3, generationCalls.get())
        val updatedPanel = regenerated.panels.first { it.id == targetPanelId }
        assertEquals(2, updatedPanel.revision)
        assertEquals("暴风雪中的特写双人剪影，冷暖逆光爆发", updatedPanel.visualPrompt)
        assertEquals(ComicPanelStatus.READY, updatedPanel.status)
        assertTrue(File(updatedPanel.imagePath).exists())
        assertNotEquals("重绘后应生成新版本文件路径", oldImagePath, updatedPanel.imagePath)
        assertEquals(listOf(oldImagePath), updatedPanel.historyImagePaths)

        assertEquals(1, regenerated.panels[0].revision)
    }

    @Test
    fun pipeline_adaptChapter_leavesChapterUnwrittenOnRemoteFailure() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val failingLlm = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult {
                throw RuntimeException("simulated network failure")
            }

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(false, 0, "fail")
        }

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = failingLlm,
            panelImageGenerator = { _, _, _, out -> Result.success(out) }
        )

        val error = runCatching {
            pipeline.adaptChapter(
                projectId = "proj_fb",
                chapterId = "ch_fb_1",
                chapterTitle = "降级演练",
                chapterText = "沈砚说：“别怕。”\n林晚点头。\n风起云涌。\n夜色渐深。\n钟声敲响。\n秘密揭晓。",
                llmProfile = AgentModelProfile(
                    id = "p",
                    name = "P",
                    providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                    baseUrl = "https://example.invalid/v1",
                    modelName = "m",
                    apiKeyAlias = "a"
                ),
                apiKey = "sk-key"
            )
        }.exceptionOrNull()
        assertEquals("simulated network failure", error?.message)
        assertTrue(store.loadChapter("proj_fb", "ch_fb_1") == null)
    }

    @Test
    fun pipeline_adaptChapter_rethrowsCancellationException() = runTest {
        val store = ComicBookStore(tempFolder.root)
        val cancellingLlm = object : AgentLlmBackend {
            override suspend fun completeWithTools(
                profile: AgentModelProfile,
                apiKey: String,
                messages: List<AgentLlmMessage>,
                tools: List<AgentToolSpec>
            ): AgentLlmTurnResult {
                throw CancellationException("user cancelled")
            }

            override suspend fun inspectImageWithVision(
                profile: AgentModelProfile,
                apiKey: String,
                imageFile: File,
                expectedDescription: String
            ): VisionInspectionResult = VisionInspectionResult(false, 0, "cancelled")
        }

        val pipeline = ComicGenerationPipeline(
            comicStore = store,
            llmBackend = cancellingLlm,
            panelImageGenerator = { _, _, _, out -> Result.success(out) }
        )

        try {
            pipeline.adaptChapter(
                projectId = "proj_cancel",
                chapterId = "ch_cancel_1",
                chapterTitle = "取消测试",
                chapterText = "测试正文",
                llmProfile = AgentModelProfile(
                    id = "p",
                    name = "P",
                    providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                    baseUrl = "https://example.invalid/v1",
                    modelName = "m",
                    apiKeyAlias = "a"
                ),
                apiKey = "sk-key"
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // expected
        }
    }

    @Test
    fun automaticPlanReusesPaidFirstChunkFromLegacySixteenPanelPlan() = runTest {
        val text = "雨".repeat(12_000) + "雪".repeat(2_000)
        val profile = AgentModelProfile(id = "p", name = "Mock", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://example.invalid/v1", modelName = "mock", apiKeyAlias = "mock")
        var calls = 0
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult {
                calls++
                if (calls == 2) throw CancellationException("第二段中断")
                return AgentLlmTurnResult(content = """{"panels":[{"visual_prompt":"分段$calls"},{"visual_prompt":"夜景"}]}""")
            }
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected vision call")
        }
        suspend fun adapt(target: Int) = ComicGenerationPipeline(ComicBookStore(tempFolder.root), llmBackend = backend,
            panelImageGenerator = { _, _, _, _ -> error("unexpected drawing") }).adaptChapter(
            "p", "ch", "风雪", text, llmProfile = profile, apiKey = "mock", targetPanelCount = target)
        assertTrue(runCatching { adapt(16) }.exceptionOrNull() is CancellationException)
        // 原自动计划与显式 16 格的请求摘要和分段提示词相同。
        val chapter = adapt(0)
        assertEquals(3, calls)
        assertEquals("分段1", chapter.panels.first().visualPrompt)
        assertEquals("分段3", chapter.panels[2].visualPrompt)
    }

    @Test
    fun interruptedSecondChunkResumesWithTheFirstRemoteResponseAfterRestart() = runTest {
        val text = "雨".repeat(12_000) + "雪".repeat(2_000)
        val profile = AgentModelProfile(id = "p", name = "Mock", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://example.invalid/v1", modelName = "mock", apiKeyAlias = "mock")
        var calls = 0
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult {
                calls++
                if (calls == 2) throw CancellationException("第二段中断")
                return AgentLlmTurnResult(content = """{"panels":[{"visual_prompt":"分段$calls"},{"visual_prompt":"夜景"}]}""")
            }
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected vision call")
        }
        suspend fun adapt() = ComicGenerationPipeline(ComicBookStore(tempFolder.root), llmBackend = backend,
            panelImageGenerator = { _, _, _, _ -> error("unexpected drawing") }).adaptChapter(
            "p", "ch", "风雪", text, llmProfile = profile, apiKey = "mock", targetPanelCount = 4)
        assertTrue(runCatching { adapt() }.exceptionOrNull() is CancellationException)
        val file = ComicBookStore(tempFolder.root).adaptationResumeFile("p", "ch")
        assertTrue(file.isFile)
        val original = file.readText()
        assertTrue(original.contains("分段1"))
        for (broken in listOf("{", original.replace("分段1", "分段9"))) {
            file.writeText(broken)
            assertTrue(runCatching { adapt() }.exceptionOrNull() is ComicCheckpointException)
            assertEquals(2, calls)
            assertEquals(broken, file.readText())
        }
        // Simulate a paid first chunk saved before the independent-framing instructions were added.
        val json = kotlinx.serialization.json.Json
        val payload = json.parseToJsonElement(original) as kotlinx.serialization.json.JsonObject
        val saved = json.decodeFromString<AdaptResumeCheckpoint>(
            (payload.getValue("content") as kotlinx.serialization.json.JsonPrimitive).content)
        val messages = ComicScriptAdapter.buildComicScriptMessages("风雪", ComicScriptAdapter.completeChunks(text).first(),
            targetPanelCount = 2, chunkAllocation = true, legacyFraming = true)
        val oldPart = saved.completedParts.getValue(0).copy(
            promptDigest = comicRequestDigest(*messages.map { it.content }.toTypedArray()))
        assertNotEquals(oldPart.promptDigest, saved.completedParts.getValue(0).promptDigest)
        file.writePaidCheckpoint(json.encodeToString(AdaptResumeCheckpoint.serializer(),
            saved.copy(completedParts = mapOf(0 to oldPart))))
        val chapter = adapt()
        assertEquals(3, calls)
        assertEquals("分段1", chapter.panels.first().visualPrompt)
        assertEquals("分段3", chapter.panels[2].visualPrompt)
        assertFalse(file.exists())
    }

    @Test
    fun budgetStopAndFailedChapterCommitKeepPaidChunksUntilSavedOrSourceChanges() = runTest {
        val text = "雨".repeat(12_000) + "雪".repeat(2_000)
        val profile = AgentModelProfile("p", "Mock", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid/v1", "mock", "mock")
        val prompts = mutableListOf<String>()
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult {
                prompts += messages.last().content.orEmpty()
                val n = prompts.size
                return AgentLlmTurnResult(content = """{"panels":[{"visual_prompt":"分段$n"},{"visual_prompt":"收尾$n"}]}""")
            }
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected review")
        }
        val root = tempFolder.root
        var checks = 0
        val failing = ComicBookStore(root) { _, file ->
            check(file.name == "chapter.json")
            throw java.io.IOException("模拟整话提交失败")
        }
        suspend fun adapt(id: String, store: ComicBookStore, source: String = text) = ComicGenerationPipeline(
            store, llmBackend = backend, panelImageGenerator = { _, _, _, _ -> error("unexpected drawing") },
            budgetCheck = { _, _, _ -> if (++checks == 2) throw BudgetExceededException("暂停第二段") }
        ).adaptChapter("p", id, "风雪", source, llmProfile = profile, apiKey = "mock", targetPanelCount = 4)

        val checkpoint = failing.adaptationResumeFile("p", "ch")
        assertTrue(runCatching { adapt("ch", ComicBookStore(root)) }.exceptionOrNull() is BudgetExceededException)
        assertEquals(1, prompts.size)
        assertTrue(checkpoint.isFile)
        assertTrue(runCatching { adapt("ch", failing) }.exceptionOrNull() is java.io.IOException)
        assertEquals(2, prompts.size)
        assertTrue(checkpoint.readText().contains("分段2"))
        assertTrue(ComicBookStore(root).loadChapter("p", "ch") == null)
        val saved = adapt("ch", ComicBookStore(root))
        assertEquals(2, prompts.size)
        assertEquals(3, checks)
        assertEquals(listOf("分段1", "收尾1", "分段2", "收尾2"), saved.panels.map { it.visualPrompt })
        assertFalse(checkpoint.exists())

        assertTrue(runCatching { adapt("changed", failing) }.exceptionOrNull() is java.io.IOException)
        assertEquals(4, prompts.size)
        val revised = adapt("changed", ComicBookStore(root), "晴" + text.drop(1))
        assertEquals(6, prompts.size)
        assertTrue(prompts[4].contains("晴雨"))
        assertTrue(prompts[5].contains("收尾5"))
        assertEquals(listOf("分段5", "收尾5", "分段6", "收尾6"), revised.panels.map { it.visualPrompt })
    }

    @Test
    fun remoteFailureStopsAdaptationAndOnlyValidatedPaidChunksResume() = runTest {
        val text = "雨".repeat(12_000) + "雪".repeat(12_000) + "风起。"
        val profile = AgentModelProfile("p", "Mock", AgentProviderKind.OPENAI_COMPATIBLE,
            "https://example.invalid/v1", "mock", "mock")
        val prompts = mutableListOf<String>()
        val backend = object : AgentLlmBackend {
            override suspend fun completeWithTools(profile: AgentModelProfile, apiKey: String,
                messages: List<AgentLlmMessage>, tools: List<AgentToolSpec>): AgentLlmTurnResult {
                prompts += messages.last().content.orEmpty()
                val n = prompts.size
                if (n == 1) error("远程失败")
                if (n == 4) throw CancellationException("第三段中断")
                return AgentLlmTurnResult(content = """{"panels":[{"visual_prompt":"分段$n"},{"visual_prompt":"收尾$n"}]}""")
            }
            override suspend fun inspectImageWithVision(profile: AgentModelProfile, apiKey: String,
                imageFile: File, expectedDescription: String): VisionInspectionResult = error("unexpected review")
        }
        suspend fun adapt() = ComicGenerationPipeline(ComicBookStore(tempFolder.root), llmBackend = backend,
            panelImageGenerator = { _, _, _, _ -> error("unexpected drawing") }).adaptChapter(
            "p", "ch", "风雪", text, llmProfile = profile, apiKey = "mock", targetPanelCount = 6)
        assertEquals("远程失败", runCatching { adapt() }.exceptionOrNull()?.message)
        assertEquals(1, prompts.size)
        assertTrue(runCatching { adapt() }.exceptionOrNull() is CancellationException)
        assertEquals(4, prompts.size)
        assertTrue(prompts[2].contains("收尾2"))
        val chapter = adapt()
        assertEquals(5, prompts.size)
        assertTrue(prompts.last().contains("收尾3"))
        assertEquals(listOf("分段2", "收尾2", "分段3", "收尾3", "分段5", "收尾5"),
            chapter.panels.map { it.visualPrompt })
    }

    @Test
    fun pipelineChunksTextAndPreservesDialogueInsideCommas() = runTest {
        val pipeline = ComicGenerationPipeline(ComicBookStore(tempFolder.root), panelImageGenerator = { _, _, _, out -> Result.success(out) })
        val quote = "先别走，听我解释；等一等。"
        val text = "雨".repeat(18000) + "\n沈砚说：“$quote”"
        val chapter = pipeline.adaptChapter("project", "ch", "long", text, targetPanelCount = 16)
        assertEquals(16, chapter.panels.size)
        assertEquals(text.length, chapter.processedChars)
        assertEquals(1, chapter.fidelityReport?.coveredDialogues)
        val short = pipeline.adaptChapter("project", "ch2", "short", "沈砚说：“$quote”")
        assertEquals(1, short.panels.flatMap { it.bubbles }.count { it.text == quote })
        assertTrue(short.panels.none { it.visualPrompt.contains("听我解释") })
        val oversized = listOf("雨".repeat(49000) + "“结局”", "雨".repeat(47998) + "“别走，听我解释。”")
        for (source in oversized) {
            val error = runCatching { pipeline.adaptChapter("project", "ch3", "超长", source, targetPanelCount = 4) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException && error.message.orEmpty().contains("自动分话"))
            assertTrue(ComicBookStore(tempFolder.root).loadChapter("project", "ch3") == null)
        }
    }

    @Test
    fun automaticLongChapterUsesTheSamePlanForPreviewAndOfflinePanels() = runTest {
        val text = "雨".repeat(12000) + "雪".repeat(2000)
        val parts = ComicScriptAdapter.completeChunks(text)
        assertEquals(listOf(47, 8), ComicScriptAdapter.panelTargets(parts, 0))
        assertEquals(listOf(3, 2), ComicScriptAdapter.panelTargets(parts, 5))
        assertEquals(55, ComicScriptAdapter.estimateEpisodePanelCount(text))
        fun cost(target: Int?) = ComicGenerationPipeline.estimateBatchComicCostCny(
            listOf(ComicBatchChapterInput(1, "风雪", text)), ComicBatchJobMetadata(targetPanelCount = target),
            emptyList(), emptyList(), null, "", 0.5, null, "")
        assertEquals(55.0, cost(null), 0.0001)
        assertEquals(5.0, cost(5), 0.0001)
        val pipeline = ComicGenerationPipeline(ComicBookStore(tempFolder.root), panelImageGenerator = { _, _, _, _ -> error("unused") })
        val chapter = pipeline.adaptChapter("p", "ch", "风雪", text)
        assertEquals(55, chapter.panels.size)
        assertEquals(text.length, chapter.processedChars)
        assertFalse(chapter.truncated)
    }

    @Test
    fun buildComicScriptMessages_respectsTargetPanelCountAndClampsBounds() {
        val defaultMessages = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "默认章",
            chapterText = "雨夜天台，风声呼啸。"
        )
        assertTrue(defaultMessages[0].content.orEmpty().contains("12–20"))

        val exactMessages = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "精准格数",
            chapterText = "雨夜天台，风声呼啸。",
            targetPanelCount = 18
        )
        assertTrue(exactMessages[0].content.orEmpty().contains("18 格"))

        val clampedLow = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "下限钳制",
            chapterText = "雨夜天台。",
            targetPanelCount = 1
        )
        assertTrue(clampedLow[0].content.orEmpty().contains("4 格"))

        val clampedHigh = ComicScriptAdapter.buildComicScriptMessages(
            chapterTitle = "上限钳制",
            chapterText = "雨夜天台。",
            targetPanelCount = 120
        )
        assertTrue(clampedHigh[0].content.orEmpty().contains("80 格"))
    }

    @Test
    fun adaptChapterOffline_respectsTargetPanelCountAndClampsToValidRange() {
        val novelText = (1..20).joinToString("\n\n") { i ->
            "第${i}段：沈砚在雨中前行，冷声道：“第${i}条线索就在前方。”"
        }

        val defaultChapter = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_target",
            chapterId = "ch_default",
            chapterTitle = "默认离线",
            chapterText = novelText,
            characters = sampleCharacters,
            scenes = sampleScenes
        )
        assertTrue("targetPanelCount=null 应保持 6..12 格", defaultChapter.panels.size in 6..12)

        val exact16 = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_target",
            chapterId = "ch_16",
            chapterTitle = "精准16格",
            chapterText = novelText,
            targetPanelCount = 16
        )
        assertEquals(16, exact16.panels.size)

        val clampedMin = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_target",
            chapterId = "ch_min",
            chapterTitle = "钳制下限",
            chapterText = novelText,
            targetPanelCount = 2
        )
        assertEquals(4, clampedMin.panels.size)

        val withinNewCap = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_target",
            chapterId = "ch_60",
            chapterTitle = "60格商业容量",
            chapterText = novelText,
            targetPanelCount = 60
        )
        assertEquals(60, withinNewCap.panels.size)

        val clampedMax = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_target",
            chapterId = "ch_max",
            chapterTitle = "钳制上限",
            chapterText = novelText,
            targetPanelCount = 120
        )
        assertEquals(80, clampedMax.panels.size)
    }

    @Test
    fun splitLongChapterText_splitsOnParagraphBoundariesAndEnforcesFourChunkHardCap() {
        val shortText = "第一段。\n\n第二段。"
        assertEquals(listOf(shortText), ComicScriptAdapter.splitLongChapterText(shortText))
        assertTrue(ComicScriptAdapter.splitLongChapterText("   \n  ").isEmpty())

        // 构造 ~25,000 字多段正文（每段约 500 字）
        val paragraphs50 = (1..50).map { idx ->
            "段落${idx.toString().padStart(2, '0')}：" + "暴雨倾盆霓虹闪烁。".repeat(54)
        }
        val mediumLongText = paragraphs50.joinToString("\n\n")
        assertTrue(mediumLongText.length in 22_000..28_000)

        val mediumChunks = ComicScriptAdapter.splitLongChapterText(mediumLongText, maxChunkChars = 12_000)
        assertEquals(3, mediumChunks.size)
        assertTrue(mediumChunks.all { it.length <= 12_000 })
        // 校验按段落边界切分：重新拼回各段应完整保留全部 50 段
        val reconstructedParagraphs = mediumChunks.flatMap { it.split("\n\n") }
        assertEquals(paragraphs50, reconstructedParagraphs)

        // 构造 >60,000 字超长正文，校验硬上限 4 片 / 48,000 字
        val hugeText = (1..140).joinToString("\n\n") { idx ->
            "超长段${idx.toString().padStart(3, '0')}：" + "风雪夜归人影幢幢。".repeat(54)
        }
        assertTrue(hugeText.length > 60_000)

        val cappedChunks = ComicScriptAdapter.splitLongChapterText(hugeText, maxChunkChars = 12_000)
        assertEquals(4, cappedChunks.size)
        assertTrue(cappedChunks.all { it.length <= 12_000 })
        assertTrue(cappedChunks.sumOf { it.length } <= 48_000)
    }

    @Test
    fun mergeChunkedChapters_concatenatesReindexesPanelsAndReassignsPages() {
        val baseChapter = ComicChapter(
            id = "ch_merged",
            projectId = "proj_merge",
            chapterNumber = 3,
            title = "合并长章",
            format = ComicFormat.MANGA_PAGE,
            artStyle = ComicArtStyle.MANHWA_PAINTED
        )

        val chunk1 = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_merge",
            chapterId = "ch_merged_c1",
            chapterTitle = "合并长章(1)",
            chapterText = "沈砚推开铁门：“第一段开始。”\n\n暴雨灌入走廊。",
            format = ComicFormat.MANGA_PAGE,
            targetPanelCount = 6
        )
        val chunk2 = ComicScriptAdapter.adaptChapterOffline(
            projectId = "proj_merge",
            chapterId = "ch_merged_c2",
            chapterTitle = "合并长章(2)",
            chapterText = "林晚回身：“第二段高潮！”\n\n闪电劈落天台。",
            format = ComicFormat.MANGA_PAGE,
            targetPanelCount = 5
        )

        val merged = ComicScriptAdapter.mergeChunkedChapters(baseChapter, listOf(chunk1, chunk2))

        assertEquals("ch_merged", merged.id)
        assertEquals(11, merged.panels.size)
        assertEquals((0 until 11).toList(), merged.panels.map { it.panelIndex })
        assertEquals(
            (1..11).map { "ch_merged_p${it.toString().padStart(2, '0')}" },
            merged.panels.map { it.id }
        )

        // 气泡 ID 与新 panelId 对齐且全局唯一
        val allBubbleIds = merged.panels.flatMap { panel ->
            panel.bubbles.map { bubble ->
                assertTrue(bubble.id.startsWith("${panel.id}_b"))
                bubble.id
            }
        }
        assertEquals(allBubbleIds.size, allBubbleIds.toSet().size)

        // 页漫分页覆盖所有新 panelId，且每个 panel.pageIndex 与页面索引同步
        assertEquals(merged.panels.map { it.id }, merged.pages.flatMap { it.panelIds })
        val expectedPageByPanel = merged.pages.flatMap { page ->
            page.panelIds.map { panelId -> panelId to page.pageIndex }
        }.toMap()
        merged.panels.forEach { panel ->
            assertEquals(expectedPageByPanel[panel.id], panel.pageIndex)
        }
    }

    @Test
    fun repeatedDialogueConsumesOneSpeechRangeAndRtlMirrorsAutomaticAnchors() {
        val text = "甲说：“等我。”乙也说：“等我。”"
        val chapter = ComicScriptAdapter.buildFallbackComicChapter("book", "ch", "重逢", text,
            minPanels = 1, maxPanels = 1, readingDirection = ComicReadingDirection.RTL)
        val panel = chapter.panels.single()
        val lines = panel.bubbles.filter { it.type == ComicBubbleType.SPEECH }
        assertEquals(listOf(ComicBubbleAnchor.TOP_RIGHT, ComicBubbleAnchor.TOP_LEFT), lines.map { it.anchor })
        assertEquals(listOf("甲", "乙"), lines.map { it.speaker })
        assertEquals(2, ComicScriptAdapter.evaluateDialogueCoverage(text, chapter).coveredDialogues)
        val wrongSpeaker = panel.copy(bubbles = lines.map { it.copy(speaker = "甲") })
        assertEquals(1, ComicScriptAdapter.evaluateDialogueCoverage(text, chapter.copy(panels = listOf(wrongSpeaker))).coveredDialogues)
        val partial = panel.copy(bubbles = listOf(lines.first(), lines.last().copy(type = ComicBubbleType.NARRATION)))
        val result = ComicScriptAdapter.evaluateDialogueCoverage(text, chapter.copy(panels = listOf(partial)))
        assertEquals(1, result.coveredDialogues)
        assertEquals(listOf("等我。"), result.missingSnippets)
        val split = panel.copy(bubbles = listOf(lines.first().copy(text = "等"), lines.first().copy(id = "second", text = "我。")))
        assertEquals(1, ComicScriptAdapter.evaluateDialogueCoverage(text, chapter.copy(panels = listOf(split))).coveredDialogues)
    }

    @Test
    fun evaluateDialogueCoverage_checksChineseAndEnglishDialoguesAndBuildsOutcome() {
        val novelText = """
            沈砚冷声道：“你明知道今晚是个陷阱，为什么还要来？”
            林晚抬头回应：「因为只有在这里，才能拿到真正的账本。」
            黑衣人怒吼道："Stop right there! Drop the watch!"
            沈砚低声补充：“十分钟后在北门汇合。”
        """.trimIndent()

        // 1. 完整覆盖场景
        val fullChapter = ComicChapter(
            id = "ch_cov_full",
            projectId = "proj_cov",
            chapterNumber = 1,
            title = "全覆盖",
            panels = listOf(
                ComicPanel(
                    id = "ch_cov_full_p01",
                    panelIndex = 0,
                    visualPrompt = "雨夜天台",
                    bubbles = listOf(
                        ComicSpeechBubble("b1", "沈砚", "你明知道今晚是个陷阱，为什么还要来？"),
                        ComicSpeechBubble("b2", "林晚", "因为只有在这里，才能拿到真正的账本。")
                    )
                ),
                ComicPanel(
                    id = "ch_cov_full_p02",
                    panelIndex = 1,
                    visualPrompt = "天台对峙",
                    bubbles = listOf(
                        ComicSpeechBubble("b3", "黑衣人", "Stop right there! Drop the watch!"),
                        ComicSpeechBubble("b4", "沈砚", "十分钟后在北门汇合。")
                    )
                )
            )
        )
        val fullReport = ComicScriptAdapter.evaluateDialogueCoverage(novelText, fullChapter)
        assertEquals(4, fullReport.totalNovelDialogues)
        assertEquals(4, fullReport.coveredDialogues)
        assertEquals(1.0f, fullReport.coverageRatio, 0.001f)
        assertTrue(fullReport.missingSnippets.isEmpty())

        // 2. 部分覆盖场景（缺失第 3、4 句）
        val partialChapter = fullChapter.copy(panels = listOf(fullChapter.panels.first()))
        val partialReport = ComicScriptAdapter.evaluateDialogueCoverage(novelText, partialChapter)
        assertEquals(4, partialReport.totalNovelDialogues)
        assertEquals(2, partialReport.coveredDialogues)
        assertEquals(0.5f, partialReport.coverageRatio, 0.001f)
        assertEquals(2, partialReport.missingSnippets.size)
        assertTrue(partialReport.missingSnippets.any { it.contains("Stop right there!") })
        assertTrue(partialReport.missingSnippets.any { it.contains("十分钟后在北门汇合") })

        // 3. 无对白正文场景 + ComicAdaptationOutcome 构造验证
        val noDialogueReport = ComicScriptAdapter.evaluateDialogueCoverage("暴雨倾盆，夜色如墨。", partialChapter)
        assertEquals(0, noDialogueReport.totalNovelDialogues)
        assertEquals(0, noDialogueReport.coveredDialogues)
        assertEquals(1.0f, noDialogueReport.coverageRatio, 0.001f)
        assertTrue(noDialogueReport.missingSnippets.isEmpty())

        val outcome = ComicAdaptationOutcome(
            chapter = partialChapter,
            usedOfflineFallback = true,
            fallbackReason = "timeout",
            fidelityReport = partialReport
        )
        assertTrue(outcome.usedOfflineFallback)
        assertEquals("timeout", outcome.fallbackReason)
        assertEquals(partialReport, outcome.fidelityReport)
    }

    @Test
    fun parseComicChapter_extractsLightingKeyAccentHintAndPreservesNegativeGuards() {
        val raw = """
            {
              "title": "暗潮",
              "panels": [
                {
                  "aspect": "3:4",
                  "visualPrompt": "silhouette standing in rain",
                  "lighting_key": "暗调剪影",
                  "accent_color_hint": "冰青 #62B1C7",
                  "bubbles": []
                },
                {
                  "aspect": "3:4",
                  "visualPrompt": "quiet white corridor",
                  "lighting_key": "HIGH_KEY",
                  "accent_color_hint": "none",
                  "bubbles": []
                }
              ]
            }
        """.trimIndent()
        val chapter = ComicScriptAdapter.parseComicChapterFromLlmJson(
            rawText = raw,
            projectId = "p1",
            chapterId = "c1",
            chapterTitle = "暗潮",
            format = ComicFormat.ILLUSTRATION_PAGE,
            artStyle = ComicArtStyle.FINE_GRAYSCALE
        )
        assertEquals(ComicLightingKey.LOW_KEY_SILHOUETTE, chapter.panels[0].lightingKey)
        assertEquals("冰青 #62B1C7", chapter.panels[0].accentColorHint)
        assertEquals(ComicLightingKey.HIGH_KEY, chapter.panels[1].lightingKey)
        assertEquals("", chapter.panels[1].accentColorHint)

        val customPanel = chapter.panels[0].copy(
            customStyleApplied = true,
            drawnStyle = ComicStyleSnapshot(
                name = "spot",
                prompt = "soft grayscale with localized spot color",
                negativePrompt = "glossy 3d, bad anatomy",
                accentPaletteHex = listOf("#62B1C7")
            )
        )
        val effectiveNeg = ComicArtStyle.FINE_GRAYSCALE.effectiveNegativePrompt(customPanel)
        assertTrue(effectiveNeg.contains("glossy 3d"))
        assertTrue(effectiveNeg.contains("bad anatomy"))
        assertTrue("Built-in negative guard should be preserved", effectiveNeg.contains("watermark", ignoreCase = true) || effectiveNeg.contains("text", ignoreCase = true))

        val merged = chapter.panels[1].mergeEditorDraft(
            expected = chapter.panels[1],
            draft = chapter.panels[1].copy(lightingKey = ComicLightingKey.LOW_KEY_SILHOUETTE, accentColorHint = "绯红")
        )
        assertEquals(ComicLightingKey.LOW_KEY_SILHOUETTE, merged.lightingKey)
        assertEquals("绯红", merged.accentColorHint)
    }
}
