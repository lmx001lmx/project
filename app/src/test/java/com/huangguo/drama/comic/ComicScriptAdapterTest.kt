package com.huangguo.drama.comic

import com.huangguo.drama.agent.AgentLlmBackend
import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentLlmTurnResult
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.AgentToolSpec
import com.huangguo.drama.agent.VisionInspectionResult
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
            outputFile.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, panel.revision.toByte()))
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
        val portraitMap = mapOf(
            "沈砚" to "/tmp/portraits/shen.png",
            "林晚" to "/tmp/portraits/lin.png"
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
        assertEquals(listOf("/tmp/portraits/shen.png"), receivedRefs[0])
        assertEquals(listOf("/tmp/portraits/shen.png", "/tmp/portraits/lin.png"), receivedRefs[1])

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

        assertEquals(1, regenerated.panels[0].revision)
    }

    @Test
    fun pipeline_adaptChapter_fallsBackGracefullyWhenLlmThrowsNonCancellationError() = runTest {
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

        val chapter = pipeline.adaptChapter(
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

        assertTrue("降级模式仍应生成 6..12 格", chapter.panels.size in 6..12)
        assertTrue(store.loadChapter("proj_fb", "ch_fb_1") != null)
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
}
