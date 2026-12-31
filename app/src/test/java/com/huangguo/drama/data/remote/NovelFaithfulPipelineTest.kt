package com.huangguo.drama.data.remote

import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.ComicAspectRatio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class NovelFaithfulPipelineTest {

    private lateinit var server: MockWebServer
    private lateinit var support: HttpAdapterSupport
    private lateinit var generator: LlmScriptGenerator
    private lateinit var tempDir: File

    private val widescreenNovelProject = DramaProject(
        id = "proj_novel_16_9",
        title = "江畔旧雨",
        genre = DramaGenre.ANCIENT_MYSTERY,
        logline = "江南秋雨夜，旧书铺掌柜循着一封泛黄家书追查十年前沉船旧案",
        visualStyle = "35mm胶片真人电影写实质感，江南湿润青灰自然光影",
        aspectRatio = ComicAspectRatio.LANDSCAPE_16_9.ratio,
        defaultProviderId = "seedance",
        storyBibleNotes = "时代背景为民国初年江南水乡；全片保持克制写实的电影叙事风格，禁止穿越与现代元素；主角沈明远左手虎口有旧伤疤。"
    )

    private val existingCharacters = listOf(
        CharacterAsset(
            id = "char_smy",
            projectId = "proj_novel_16_9",
            name = "沈明远",
            roleTag = "主角",
            appearancePrompt = "32岁清瘦书生面容，眉宇温和沉静，左手虎口有旧伤疤",
            wardrobePrompt = "洗旧藏青色棉布长衫，灰布围巾",
            outfitState = "雨夜微湿长衫"
        ),
        CharacterAsset(
            id = "char_lqz",
            projectId = "proj_novel_16_9",
            name = "林青芷",
            roleTag = "关键人物",
            appearancePrompt = "27岁温婉克制的江南女子，黑发挽低髻，眼神微带忧思",
            wardrobePrompt = "素雅月白布旗袍配深灰针织披肩"
        )
    )

    private val existingScenes = listOf(
        SceneAsset(
            id = "scene_ferry",
            projectId = "proj_novel_16_9",
            name = "青石古渡口",
            environmentPrompt = "秋雨细密的江南石阶渡口，乌篷船泊在芦苇荡旁，灯笼在雾中微明",
            lightingStyle = "阴雨青灰自然漫射光配岸边微弱油灯暖光"
        )
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        support = HttpAdapterSupport(OkHttpClient())
        generator = LlmScriptGenerator(support).apply {
            defaultBudgetGate = { _, _ -> }
        }
        tempDir = Files.createTempDirectory("novel_faithful_pipeline_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    private fun ids(count: Int) = (1..count).joinToString(",", "[", "]") { "\"S${it.toString().padStart(3, '0')}\"" }

    private fun enqueueScript(content: String, finish: String = "stop") {
        server.enqueue(MockResponse().setBody(
            """{"choices":[{"finish_reason":"$finish","message":{"content":${JsonPrimitive(content)}}}]}"""))
    }

    @Test
    fun `invalid paid results never become local or partial chapters`() = runTest {
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val group = """{"shots":[{"visualPrompt":"过桥"}]}"""
        for (groups in listOf("", """{"shots":[{}]}""", """{"shots":[{"visualPrompt":"桥"},{}]}""", "$group,$group")) {
            enqueueScript("""{"episodes":[$groups]}""")
            val result = runCatching { generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "桥", "先过桥，后下雨。") }
            assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        }
        enqueueScript("""{"episodes":[$group]}""", "length")
        assertTrue(runCatching { generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "桥", "先过桥，后下雨。") }.isFailure)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `repeated dialogue continues from first match including short tails and retries only failed part`() = runTest {
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val text = "“你千万不要回头。”刺客出现。“你千万不要回头。”"
        enqueueScript("""{"episodes":[{"shots":[{"sourceIds":${ids(1)},"visualPrompt":"桥头","dialogue":"你千万不要回头。"}]}]}""", "length")
        server.enqueue(MockResponse().setResponseCode(500))
        suspend fun adapt() = generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "桥", text, targetShotCount = 20)
        assertTrue(runCatching { adapt() }.isFailure)
        assertEquals(2, server.requestCount)
        assertTrue(server.takeRequest().body.readUtf8().contains("约 20 个漫画分镜"))
        assertTrue(server.takeRequest().body.readUtf8().substringAfterLast("原著章节正文").contains("刺客出现"))
        enqueueScript("""{"episodes":[{"shots":[{"sourceIds":${ids(2)},"visualPrompt":"刺客出现","narration":"刺客出现。","dialogue":"你千万不要回头。"}]}]}""")
        val result = adapt()
        assertEquals(listOf("桥头", "刺客出现"), result.shots.map { it.visualPrompt })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `truncation allocates shots for the remaining source and keeps prior facts`() = runTest {
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val tail = "风雪漫天。".repeat(180)
        enqueueScript("""{"episodes":[{"storyMemorySummary":"桥已断。","shots":[{"sourceIds":${ids(2)},"visualPrompt":"桥头","narration":"木桥断裂。","dialogue":"沈明远：别过去！"}]}]}""", "length")
        enqueueScript("""{"storyMemorySummary":"雪落。","episodes":[{"shots":[{"sourceIds":${ids(180)},"visualPrompt":"风雪漫天","narration":"风雪漫天。"}]}]}""")
        val result = generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "桥",
            "木桥断裂。“别过去！”$tail", previousChapterSummary = "未解伏笔：船票失踪。", targetShotCount = 1)
        server.takeRequest()
        val next = server.takeRequest().body.readUtf8()
        assertTrue(next.contains("约 5 个漫画分镜"))
        assertFalse(next.substringAfterLast("原著章节正文").contains("别过去"))
        for (fact in listOf("船票失踪", "木桥断裂", "风雪漫天")) assertTrue(result.storyMemorySummary.contains(fact))
    }

    @Test
    fun `unmatched last shot and partial repeated continuation cannot be saved`() = runTest {
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val first = """{"sourceIds":${ids(1)},"visualPrompt":"断桥","narration":"木桥断裂。"}"""
        enqueueScript("""{"episodes":[{"shots":[$first,{"visualPrompt":"无关场景","narration":"夕阳西下"}]}]}""", "length")
        suspend fun adapt(n: Int) = generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, n, "桥", "木桥断裂。刺客出现。")
        assertTrue(runCatching { adapt(1) }.isFailure)
        assertEquals(1, server.requestCount)
        enqueueScript("""{"episodes":[{"shots":[$first]}]}""", "length")
        enqueueScript("""{"episodes":[{"shots":[$first,{"visualPrompt":"刺客","narration":"刺客出现"}]}]}""")
        assertTrue(runCatching { adapt(2) }.isFailure)
        assertEquals(3, server.requestCount)
    }
    @Test
    fun `chapter shots use one budget across five requests`() = runTest {
        val config = LlmModelConfig(modelName = "short-window", baseUrl = server.url("/v1").toString(), apiKey = "mock")
        repeat(5) { enqueueScript("""{"episodes":[{"shots":[{"sourceIds":${ids(1)},"visualPrompt":"江畔"}]}]}""") }
        val text = "雨".repeat(9500)
        generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "雨", text, targetShotCount = 8)
        assertEquals(5, server.requestCount)
        val targets = List(5) {
            Regex("约 (\\d+) 个漫画分镜").find(server.takeRequest().body.readUtf8())!!.groupValues[1].toInt()
        }
        assertTrue(targets.all { it > 0 })
        assertEquals(8, targets.sum())
        assertTrue(runCatching { generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "雨", text, targetShotCount = 4) }.isFailure)
        assertEquals(5, server.requestCount)
    }

    @Test
    fun `adjacent quoted speakers stay intact and mentions do not bind references`() = runTest {
        val text = "沈明远说：“快跑！林青芷已经走了。”林青芷说：「别回头！」"
        val shots = generator.adaptNovelChapterFaithfully(LlmModelConfig(apiKey = ""), widescreenNovelProject,
            1, "雨", text, existingCharacters).shots
        assertEquals(listOf("“快跑！林青芷已经走了。”", "「别回头！」"), shots.map { it.dialogue })
        assertEquals(listOf("char_smy"), shots.first().characterIds)
        assertFalse("林青芷" in shots.first().visualPrompt)
        val ids = generator.resolveShotCharacterIds("沈明远", "沈明远独坐", existingCharacters, "", "想起林青芷。")
        assertEquals(listOf("char_smy"), ids)
        assertEquals(ids, com.huangguo.drama.data.enrichShotCharacterIds(
            shots.first().copy(narration = "沈明远想起林青芷。"), existingCharacters))
        val quote = "“你看！\n「下雨了。」快走！”"
        val chunks = generator.splitLongChapterIntoChunks("天".repeat(95) + "。" + quote + "雨".repeat(90), 100)
        assertTrue(chunks.any { quote in it })
    }

    @Test
    fun `adaptNovelChapterFaithfully offline splits paragraphs preserves narration separates quoted dialogue and avoids short-drama cliches`() = runTest {
        val chapterText = """
            秋雨绵绵，青石古渡口的石阶早已被雨水浸透，远处的江面浮起一层淡淡白雾。
            沈明远撑着油纸伞停在渡口灯笼下，低声说道：“林姑娘，十年前那艘货船的账册，我终于找到了。”
            林青芷微微一怔，指尖轻拢披肩，片刻后轻声答道：“沈先生，这册子若公之于众，渡口怕是再无宁日。”
            江风掠过芦苇荡，两人谁也没有再开口，只剩雨滴敲打船篷的细碎声响。
        """.trimIndent()

        val bundle: GeneratedScriptBundle = generator.adaptNovelChapterFaithfully(
            config = LlmModelConfig(apiKey = ""),
            project = widescreenNovelProject,
            chapterNumber = 3,
            chapterTitle = "第三章 雨夜渡口",
            chapterText = chapterText,
            existingCharacters = existingCharacters,
            existingScenes = existingScenes,
            previousChapterSummary = "前两章沈明远在旧书铺夹层中发现半页泛黄船单。",
            targetShotCount = 8
        )

        assertFalse(bundle.usedRemoteLlm)
        assertEquals(3, bundle.episode.episodeNumber)
        assertEquals("第三章 雨夜渡口", bundle.episode.title)
        assertEquals(chapterText, bundle.episode.sourceNovelText)
        assertEquals(4, bundle.shots.size)

        // Shot 1: pure narrative paragraph -> narration preserved verbatim, dialogue empty
        val shot1 = bundle.shots[0]
        assertTrue(shot1.narration.contains("秋雨绵绵，青石古渡口的石阶早已被雨水浸透"))
        assertEquals("", shot1.dialogue)

        // Shot 2: mixed narrative + quoted dialogue -> separated cleanly
        val shot2 = bundle.shots[1]
        assertTrue(shot2.dialogue.contains("林姑娘，十年前那艘货船的账册，我终于找到了。"))
        assertTrue(shot2.narration.contains("沈明远撑着油纸伞停在渡口灯笼下"))
        assertFalse(shot2.narration.contains("十年前那艘货船的账册"))
        assertTrue("char_smy" in shot2.characterIds)

        // Shot 3: mixed narrative + quoted dialogue
        val shot3 = bundle.shots[2]
        assertTrue(shot3.dialogue.contains("沈先生，这册子若公之于众，渡口怕是再无宁日。"))
        assertTrue(shot3.narration.contains("林青芷微微一怔，指尖轻拢披肩"))
        assertTrue("char_lqz" in shot3.characterIds)

        // Shot 4: pure atmospheric ending -> narration preserved, dialogue empty
        val shot4 = bundle.shots[3]
        assertTrue(shot4.narration.contains("江风掠过芦苇荡"))
        assertEquals("", shot4.dialogue)

        // Verify zero short-drama cliches across episode & shots
        val allText = buildString {
            append(bundle.episode.title)
            append(bundle.episode.synopsis)
            append(bundle.episode.hookEnding)
            bundle.shots.forEach {
                append(it.visualPrompt)
                append(it.narration)
                append(it.dialogue)
                append(it.emotionMood)
            }
        }
        val forbiddenCliches = listOf("黄金钩子", "黄金三秒", "打脸", "爽剧", "下集预告", "三分钟后", "跪着", "卡点悬念", "9:16竖屏")
        forbiddenCliches.forEach { cliche ->
            assertFalse("Unexpected short-drama cliche found: $cliche", allText.contains(cliche))
        }
    }

    private fun savedChapterCheckpoints() = File(tempDir, "script_resume").walkTopDown()
        .filter { it.isFile && it.extension == "json" }.toList()

    @Test
    fun `budget pause reuses validated chunks after reopening and clears completed checkpoint`() = runTest {
        val config = LlmModelConfig(modelName = "short-window", baseUrl = server.url("/v1").toString(), apiKey = "private-key")
        val text = "前段江畔旧雨。".repeat(200) + "\n" + "后段山间清风。".repeat(200)
        fun response(name: String): MockResponse {
            val payload = """{"storyMemorySummary":"记忆$name","characters":[{"name":"林掌柜"}],"scenes":[{"name":"河堤"}],"episodes":[{"shots":[{"sourceIds":${ids(200)},"visualPrompt":"画面$name","characterName":"林掌柜","sceneName":"河堤"}]}]}"""
            return MockResponse().setBody("""{"choices":[{"message":{"content":${JsonPrimitive(payload)}}}]}""")
        }
        server.enqueue(response("甲"))
        server.enqueue(response("乙"))
        server.enqueue(response("丙"))
        var budgetChecks = 0
        suspend fun adapt(engine: LlmScriptGenerator) = withContext(ScriptRequestBudget(tempDir) { _, _, _, send ->
            if (++budgetChecks == 2) throw BudgetExceededException("pause")
            send()
        }) {
            engine.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "旧雨", text, budgetGate = { _, _ -> })
        }
        assertTrue(runCatching { adapt(generator) }.exceptionOrNull() is BudgetExceededException)
        assertEquals(1, server.requestCount)
        val checkpoint = savedChapterCheckpoints().single()
        assertEquals(File(tempDir, "script_resume"), checkpoint.parentFile?.parentFile)
        assertFalse(checkpoint.readText().contains("private-key"))
        val result = adapt(LlmScriptGenerator(support))
        assertEquals(3, budgetChecks)
        assertEquals(2, server.requestCount)
        assertEquals(listOf("画面甲", "画面乙"), result.shots.map { it.visualPrompt })
        assertEquals(listOf(1, 2), result.shots.map { it.shotIndex })
        server.takeRequest()
        val second = server.takeRequest().body.readUtf8()
        assertTrue(second.contains("前段江畔旧雨") && second.contains("林掌柜") && second.contains("河堤"))
        assertFalse(checkpoint.exists())
    }

    @Test
    fun `adaptNovelChapterFaithfully remote injects storyBibleNotes previousSummary and discards invented script text`() = runTest {
        val mockReply = """
            ```json
            {
              "storyMemorySummary": "第三章：沈明远在青石古渡口将十年前沉船账册交给林青芷，两人决定天亮前查清船东下落。",
              "characters": [
                {
                  "name": "沈明远",
                  "roleTag": "主角",
                  "appearancePrompt": "32岁清瘦书生面容，左手虎口有旧伤疤",
                  "wardrobePrompt": "藏青色棉布长衫"
                }
              ],
              "scenes": [
                {
                  "name": "青石古渡口",
                  "environmentPrompt": "秋雨江南石阶渡口与乌篷船",
                  "lightingStyle": "青灰阴雨漫射光与暖黄油灯"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": 3,
                  "title": "第三章 雨夜渡口",
                  "synopsis": "沈明远与林青芷在雨夜渡口会面，交接沉船旧账册。",
                  "hookEnding": "乌篷船渐入江雾，岸边只剩孤灯摇曳。",
                  "shots": [
                    {
                      "scale": "WS",
                      "camera": "PULL_OUT",
                      "sourceIds": ["S001"],
                      "characterName": "沈明远",
                      "sceneName": "青石古渡口",
                      "visualPrompt": "16:9电影宽屏全景，江南秋雨中的青石渡口薄雾弥漫，沈明远持油纸伞缓步走下湿滑石阶",
                      "narration": "秋雨绵绵，青石古渡口的石阶早已被雨水浸透，远处的江面浮起一层淡淡白雾。",
                      "dialogue": "",
                      "emotionMood": "沉静苍凉",
                      "durationSeconds": 6
                    },
                    {
                      "scale": "OTS",
                      "camera": "FIXED",
                      "sourceIds": ["S002"],
                      "characterName": "沈明远、林青芷",
                      "sceneName": "青石古渡口",
                      "visualPrompt": "过肩镜头，油灯暖光照亮沈明远微湿的侧脸与左手虎口旧伤，他将油纸包递向林青芷",
                      "narration": "他停在灯笼下，声音被雨声衬得格外低沉。",
                      "dialogue": "「林姑娘，十年前那艘货船的账册，我终于找到了。」",
                      "emotionMood": "克制凝重",
                      "durationSeconds": 7
                    }
                  ]
                }
              ]
            }
            ```
        """.trimIndent()

        val wrappedChatResponse = """
            {
              "choices": [
                {
                  "message": {
                    "content": ${JsonPrimitive(mockReply)}
                  }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedChatResponse))

        val previousSummary = "第二章：沈明远在旧书铺暗格中找到沉船账册线索。"
        val chapterText = "秋雨绵绵，沈明远来到青石古渡口。林青芷说：「你凭什么替我做决定！」"
        val bundle = generator.adaptNovelChapterFaithfully(
            config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-faithful-test"
            ),
            project = widescreenNovelProject,
            chapterNumber = 3,
            chapterTitle = "第三章 雨夜渡口",
            chapterText = chapterText,
            existingCharacters = existingCharacters,
            existingScenes = existingScenes,
            previousChapterSummary = previousSummary,
            targetShotCount = 6
        )

        assertTrue(bundle.usedRemoteLlm)
        assertEquals(3, bundle.episode.episodeNumber)
        assertEquals(chapterText, bundle.episode.sourceNovelText)
        assertEquals(2, bundle.shots.size)

        assertEquals("秋雨绵绵，沈明远来到青石古渡口。", bundle.shots[0].narration)
        assertEquals("", bundle.shots[0].dialogue)
        assertEquals("林青芷说：", bundle.shots[1].narration)
        assertEquals("「你凭什么替我做决定！」", bundle.shots[1].dialogue)
        assertFalse(bundle.storyMemorySummary.contains("船东下落"))
        assertTrue(bundle.episode.hookEnding.isBlank())
        assertEquals("scene_ferry", bundle.shots[0].sceneId)
        assertTrue("char_smy" in bundle.shots[1].characterIds)
        assertTrue("char_lqz" in bundle.shots[1].characterIds)

        // Verify request payload injected storyBibleNotes, previousChapterSummary, existing character & faithful rules
        val req = server.takeRequest()
        val reqBody = req.body.readUtf8()
        assertTrue(reqBody.contains("严禁魔改"))
        assertTrue(reqBody.contains("左手虎口有旧伤疤"))
        assertTrue(reqBody.contains("第二章：沈明远在旧书铺暗格中找到沉船账册线索"))
        assertTrue(reqBody.contains("青石古渡口"))
        assertTrue(reqBody.contains("sourceIds") && reqBody.contains("[S002]"))
    }


    @Test
    fun `ImageGenerationService auto-selects 1280x720 for 16_9 and 720x1280 for 9_16 when config size is default while preserving custom size`() = runTest {
        val fakePngBytes = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAYAAABytg0kAAAAEUlEQVR4nGP4z8DwH4QZYAwAR8oH+WdZbrcAAAAASUVORK5CYII="
        )
        val imageUrl = server.url("/cdn/widescreen_asset.png").toString()
        val service = ImageGenerationService(support, tempDir)

        // 1. Default config.size ("720x1280") + 16:9 project -> automatically sends "1280x720"
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"data":[{"url":"$imageUrl"}]}"""))
        server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "image/png").setBody(Buffer().write(fakePngBytes)))

        val defaultConfig = ImageModelConfig(
            providerType = ImageProviderType.OPENAI_COMPAT,
            baseUrl = server.url("/api/v3").toString(),
            modelName = "doubao-seedream-3-0-t2i-250415",
            apiKey = "sk-widescreen-img"
        )
        val portraitResult = service.generateCharacterPortrait(
            config = defaultConfig,
            character = existingCharacters.first(),
            project = widescreenNovelProject,
            outputFileName = "widescreen_portrait"
        )
        assertTrue(portraitResult.usedRemote)
        val portraitReqBody = server.takeRequest().body.readUtf8()
        assertTrue(portraitReqBody.contains("\"size\":\"1280x720\""))
        server.takeRequest() // download request

        // 2. Manual custom config.size ("1024x1024") is preserved even on 16:9 project
        assertEquals("1280x720", service.resolveEffectiveSize(defaultConfig, ComicAspectRatio.LANDSCAPE_16_9.ratio))
        assertEquals("720x1280", service.resolveEffectiveSize(defaultConfig, ComicAspectRatio.PORTRAIT_9_16.ratio))
        assertEquals("1024x1024", service.resolveEffectiveSize(defaultConfig.copy(size = "1024x1024"), ComicAspectRatio.LANDSCAPE_16_9.ratio))
    }

    @Test
    fun `wave15 lifts shot cap above 20, detects truncated JSON, and resolves dialogue speakers`() = runTest {
        val generator = LlmScriptGenerator(support)
        val longParagraphs = (1..45).joinToString("\n") { idx ->
            "第${idx}段：深秋暮色笼罩青石长街，林渊提着油纸灯笼缓缓穿过石桥，檐角雨滴落在青砖上泛起细碎涟漪，他停步望向远处的灯火低声说道：「第${idx}条线索就在前方茶馆二楼靠窗的雅间里，务必仔细核对账册。」"
        }

        val bundle = generator.adaptNovelChapterFaithfully(
            config = LlmModelConfig(apiKey = "", baseUrl = ""),
            project = widescreenNovelProject,
            chapterNumber = 1,
            chapterTitle = "第1章 长街寻踪",
            chapterText = longParagraphs,
            existingCharacters = existingCharacters,
            existingScenes = existingScenes,
            targetShotCount = 0
        )
        assertTrue("Dynamic shot count should exceed old 20-shot cap, actual=${bundle.shots.size}", bundle.shots.size > 20)
        assertTrue("Dynamic shot count should stay <= 120, actual=${bundle.shots.size}", bundle.shots.size <= 120)

        val truncatedRaw = """{"episodes":[{"episodeNumber":1,"title":"第1章","shots":[{"scale":"WS","camera":"FIXED","visualPrompt":"长街雨夜","dialogue":"「出发。」","narration":"雨夜降临"},{"scale":"CU","visualPrompt":"未闭合"""
        val extracted = generator.extractJsonPayloadWithStatus(truncatedRaw)
        assertTrue("Truncated JSON repair should flag wasTruncatedRepaired=true", extracted.wasTruncatedRepaired)
        assertTrue(extracted.json.contains("长街雨夜"))

        val charIds = generator.resolveShotCharacterIds(
            characterName = "",
            visualPrompt = "茶馆木桌特写",
            characters = existingCharacters,
            dialogue = "${existingCharacters.first().name}低声开口",
            narration = ""
        )
        assertTrue(existingCharacters.first().id in charIds)
    }

    @Test
    fun `ordinary cancellation persists validated chunk before next paid request and write failure blocks continuation`() = runTest {
        val config = LlmModelConfig(modelName = "short-window", baseUrl = server.url("/v1").toString(), apiKey = "private-key")
        val text = "前段江畔旧雨。".repeat(200) + "\n" + "后段山间清风。".repeat(200)
        fun response(name: String): MockResponse {
            val payload = """{"storyMemorySummary":"记忆$name","characters":[{"name":"林掌柜"}],"scenes":[{"name":"河堤"}],"episodes":[{"shots":[{"sourceIds":${ids(200)},"visualPrompt":"画面$name","characterName":"林掌柜","sceneName":"河堤"}]}]}"""
            return MockResponse().setBody("""{"choices":[{"message":{"content":${JsonPrimitive(payload)}}}]}""")
        }

        // 1. 第一片段完成后立即落盘，第二片段触发普通取消后，重建生成器可零重复计费续跑第一片段
        server.enqueue(response("甲"))
        server.enqueue(response("乙"))
        var budgetCalls = 0
        var cancelHook: (() -> Unit)? = null
        val job = launch {
            withContext(ScriptRequestBudget(tempDir) { _, _, _, send ->
                if (++budgetCalls == 2) {
                    val savedFiles = savedChapterCheckpoints()
                    assertEquals("第一片段完成后应在下一次付费请求前落盘断点", 1, savedFiles.size)
                    cancelHook?.invoke()
                    throw CancellationException("user cancelled before chunk 2")
                }
                send()
            }) {
                generator.adaptNovelChapterFaithfully(config, widescreenNovelProject, 1, "旧雨", text, budgetGate = { _, _ -> })
            }
        }
        cancelHook = { job.cancel() }
        job.join()
        assertEquals(1, server.requestCount)
        val persistedAfterCancel = savedChapterCheckpoints()
        assertEquals(1, persistedAfterCancel.size)

        val resumed = withContext(ScriptRequestBudget(tempDir) { _, _, _, send ->
            budgetCalls++
            send()
        }) {
            LlmScriptGenerator(support).adaptNovelChapterFaithfully(
                config, widescreenNovelProject, 1, "旧雨", text, budgetGate = { _, _ -> }
            )
        }
        assertEquals(2, server.requestCount)
        assertEquals(listOf("画面甲", "画面乙"), resumed.shots.map { it.visualPrompt })
        assertTrue(savedChapterCheckpoints().isEmpty())

        // 2. 读取前已损坏：不能确认是否已有付款结果，连首段也不得发送。
        val blockedRoot = File(tempDir, "blocked_ckpt_root").apply { mkdirs() }
        val blocker = File(blockedRoot, "script_resume").apply { writeText("blocker") }
        val engine = LlmScriptGenerator(support)
        suspend fun retry(blockAfterResponse: Boolean) = withContext(
            ScriptRequestBudget(blockedRoot) { _, _, _, send ->
                send().also { if (blockAfterResponse) blocker.writeText("blocker") }
            }
        ) {
            engine.adaptNovelChapterFaithfully(config, widescreenNovelProject, 2, "新雪", text, budgetGate = { _, _ -> })
        }
        server.enqueue(response("甲二"))
        server.enqueue(response("乙二"))
        server.enqueue(response("多余请求"))
        val blockedRequestsBefore = server.requestCount
        assertTrue(runCatching { retry(false) }.exceptionOrNull() is BudgetExceededException)
        assertEquals(blockedRequestsBefore, server.requestCount)

        // 3. 首段响应已到才失去写权限：阻止第二段；修复后复用内存中的首段。
        assertTrue(blocker.delete())
        val err = runCatching { retry(true) }.exceptionOrNull()
        assertTrue("断点落盘失败应抛出 BudgetExceededException 阻止续跑", err is BudgetExceededException)
        assertEquals("写入断点失败后不得再发出第 2 片段请求", blockedRequestsBefore + 1, server.requestCount)
        assertTrue(runCatching { retry(false) }.exceptionOrNull() is BudgetExceededException)
        assertEquals("存储仍不可用时重试不得继续计费", blockedRequestsBefore + 1, server.requestCount)
        assertTrue(blocker.delete())
        assertEquals(listOf("画面甲二", "画面乙二"), retry(false).shots.map { it.visualPrompt })
        assertEquals(blockedRequestsBefore + 2, server.requestCount)
    }
}
