package com.huangguo.drama.data

import com.huangguo.drama.data.remote.HttpAdapterSupport
import com.huangguo.drama.data.remote.LlmScriptGenerator
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class NovelMultiEpisodeSplitTest {

    private lateinit var server: MockWebServer
    private lateinit var generator: LlmScriptGenerator

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient())).apply {
            defaultBudgetGate = { _, _ -> }
        }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sampleProject(): DramaProject = DramaProject(
        id = "proj_novel_split_1",
        title = "暴雨夜的黑金继承人",
        genre = DramaGenre.DOMINEERING_CEO,
        logline = "被逐出家门的隐世继承人携黑金密令强势归来",
        defaultProviderId = "local_demo"
    )

    private fun sampleCharacters(): List<CharacterAsset> = listOf(
        CharacterAsset(
            id = "char_lead",
            projectId = "proj_novel_split_1",
            name = "沈砚舟",
            roleTag = "男主",
            appearancePrompt = "28岁冷峻禁欲系总裁，剑眉星目",
            wardrobePrompt = "定制黑色高定西装"
        ),
        CharacterAsset(
            id = "char_foil",
            projectId = "proj_novel_split_1",
            name = "顾明轩",
            roleTag = "反派",
            appearancePrompt = "29岁嚣张豪门公子",
            wardrobePrompt = "酒红丝绒礼服"
        )
    )

    private fun sampleScenes(): List<SceneAsset> = listOf(
        SceneAsset(
            id = "scene_banquet",
            projectId = "proj_novel_split_1",
            name = "天穹水晶宴会厅",
            environmentPrompt = "挑高水晶吊灯宴会厅，大理石长廊",
            lightingStyle = "高奢暖金主光与冷青轮廓光"
        ),
        SceneAsset(
            id = "scene_boardroom",
            projectId = "proj_novel_split_1",
            name = "顶层董事局密室",
            environmentPrompt = "黑曜石长桌议事厅，整面落地玻璃",
            lightingStyle = "冷青夜景逆光"
        )
    )

    private fun buildLongNovelOver1200Chars(): String {
        val part1 = buildString {
            appendLine("第一幕【开篇退婚冲突】：暴雨倾盆的天穹水晶宴会厅外，霓虹灯在湿滑的青石路面上碎成一片冷青色。")
            appendLine("沈砚舟浑身湿透地推开宴会厅沉重的鎏金大门，手中紧攥着一份泛黄的股权转让协议，指节因为用力而泛白。")
            appendLine("主桌正中，顾明轩摇晃着红酒杯冷笑出声：「沈砚舟，三年期限已到，你一个连医药费都凑不齐的落魄赘婿，也配踏进顾氏家族的订婚现场？」")
            appendLine("周围宾客哄堂大笑，顾明轩更是当众将那份退婚书撕得粉碎，雪白的纸片砸在沈砚舟肩头。")
            appendLine("沈砚舟没有弯腰去捡，只是缓缓抬起黑沉的眼眸，声音低哑却穿透整座大厅：「记住你今天撕掉的每一页纸，十分钟后，你会跪着求我签回来。」")
            appendLine("话音未落，宴会厅顶层的应急红灯突然闪烁起来，门外传来一排黑色迈巴赫整齐刹停的轰鸣声，所有宾客的笑容瞬间凝固在脸上。")
        }
        val part2 = buildString {
            appendLine("第二幕【中段身份交锋】：迈巴赫车门同时推开，十二名身穿玄黑风衣的黑金护卫列队步入宴会厅，为首的总裁特助单膝跪地。")
            appendLine("特助双手高举一枚刻着天穹集团徽记的黑金密令，朗声宣告：「天穹全球资本最高决策人沈总驾到，顾氏集团百分之五十一控股权今日正式交割！」")
            appendLine("顾明轩脸色煞白，手中的红酒杯哐当一声摔碎在地毯上，他歇斯底里地吼道：「不可能！天穹集团怎么会听命于一个被我踩在脚底三年的废物！」")
            appendLine("沈砚舟接过黑金密令，缓步走上主台，将平板电脑投屏到宴会厅巨幕之上，上面赫然滚动着顾明轩挪用三亿公款的银行流水铁证。")
            appendLine("原本附庸顾明轩的几位董事纷纷脸色大变，当场站起身倒戈表态，大厅内的舆论风向在三十秒内彻底逆转。")
            appendLine("顾明轩双腿一软踉跄后退，却在此时咬牙按下了西装口袋里的加密求助按钮，嘴角露出一抹怨毒的冷笑。")
        }
        val part3 = buildString {
            appendLine("第三幕【终局逆转清算】：顶层董事局密室的落地窗外雷声炸响，顾明轩叫嚣着幕后真正的神秘资本大佬已经带人封锁了整栋大厦。")
            appendLine("沈砚舟神色平静地端起黑曜石长桌上的冷茶，轻叩桌面三下：「你以为我等了三年，等的只是顾氏这点微末家产吗？」")
            appendLine("密室大门再次被推开，原本被顾明轩视为最后靠山的神秘大佬却径直走过他身边，俯身向沈砚舟恭敬行礼：「少主，外围暗网资金已全部收网！」")
            appendLine("顾明轩彻底瘫软在冰冷的大理石地面上，瞳孔骤缩到极致，嘴唇颤抖着连一句完整的话都说不出来。")
            appendLine("沈砚舟俯视着昔日不可一世的对手，将最终清算文件拍在桌上：「顾明轩，属于你的时代结束了，现在该清算三年前那场火灾的真相了。」")
            appendLine("就在法务团队上前控制现场的一刹那，沈砚舟的私人加密终端突然亮起一条来自海外孤岛的红色警告，一个尘封十年的代号赫然浮现。")
            appendLine("与此同时，楼下大厅的巨型LED屏突然被强行接管，一张尘封十年的旧照片缓缓浮现，顾明轩看到照片背面的日期后彻底失声，原来当年的纵火者竟然另有其人。")
            appendLine("沈砚舟缓缓戴上黑色手套，指尖划过照片边缘的焦痕，冷声说道：「当年那场大火烧毁的不只是沈家的实验室，还有我妹妹唯一的救命档案。」")
            appendLine("话音刚落，窗外盘旋的直升机探照灯猛然打进密室，一名戴着银色面具的女人推门而入，将一枚沾满灰尘的密钥放在了黑曜石长桌正中央。")
            appendLine("全场的呼吸仿佛在这一秒彻底停滞，谁也没有想到，三年前失踪的沈家二小姐竟会以这种方式重回棋局，而真正的幕后黑手此刻正站在顾明轩身后。")
        }
        return "$part1\n$part2\n$part3"
    }

    @Test
    fun `splitNovelIntoEpisodes throws IllegalArgumentException when novelText is blank`() = runTest {
        val project = sampleProject()
        val offlineConfig = LlmModelConfig(apiKey = "", baseUrl = "")

        for (blankInput in listOf("", "   ", "\n\t  \n")) {
            try {
                generator.splitNovelIntoEpisodes(
                    config = offlineConfig,
                    project = project,
                    novelText = blankInput
                )
                fail("Expected IllegalArgumentException for blank novelText")
            } catch (e: IllegalArgumentException) {
                assertEquals("请输入需要拆解的小说或剧本正文", e.message)
            }
        }
    }

    @Test
    fun `offline splitNovelIntoEpisodes splits 1200+ char novel into 3 faithful episodes with sourceNovelText and project aspect ratio`() = runTest {
        val novelText = buildLongNovelOver1200Chars()
        assertTrue("Test novel should exceed 1200 chars, actual=${novelText.length}", novelText.length >= 1200)
        val project = sampleProject().copy(aspectRatio = "16:9")

        val results = generator.splitNovelIntoEpisodes(
            config = LlmModelConfig(apiKey = "", baseUrl = ""),
            project = project,
            novelText = novelText,
            targetEpisodeCount = 3,
            characters = sampleCharacters(),
            scenes = sampleScenes()
        )

        assertEquals(3, results.size)
        results.forEachIndexed { idx, result ->
            assertFalse(result.usedRemoteLlm)
            assertEquals(idx + 1, result.episode.episodeNumber)
            assertTrue(result.episode.title.isNotBlank())
            assertTrue(result.episode.synopsis.isNotBlank())
            assertTrue(result.episode.sourceNovelText.isNotBlank())
            assertTrue(result.storyMemorySummary.isNotBlank())
            assertTrue(
                "Episode ${idx + 1} should have at least 1 shot, actual=${result.shots.size}",
                result.shots.isNotEmpty()
            )
            assertTrue(result.shots.all { it.episodeId == result.episode.id })
            assertTrue(result.shots.all { it.visualPrompt.contains("16:9") })
            assertTrue(result.shots.none { it.dialogue.contains("三分钟后，你会跪着收回去") })
            assertTrue(result.shots.any { it.scale == ShotScale.WS || it.scale == ShotScale.MS || it.scale == ShotScale.CU || it.scale == ShotScale.OTS })
        }

        // Verify faithful chapter titles (no short-drama clickbait)
        assertTrue(results[0].episode.title.contains("第1章"))
        assertTrue(results[2].episode.title.contains("第3章"))
        assertFalse(results[2].episode.title.contains("终局逆转"))

        // Verify each episode covers different paragraphs/content from the original novel
        val ep1Blob = results[0].episode.sourceNovelText + results[0].shots.joinToString { it.visualPrompt + it.dialogue + it.narration }
        val ep2Blob = results[1].episode.sourceNovelText + results[1].shots.joinToString { it.visualPrompt + it.dialogue + it.narration }
        val ep3Blob = results[2].episode.sourceNovelText + results[2].shots.joinToString { it.visualPrompt + it.dialogue + it.narration }

        assertTrue("Episode 1 should cover part 1", ep1Blob.contains("退婚") || ep1Blob.contains("暴雨"))
        assertTrue("Episode 2 should cover part 2", ep2Blob.contains("迈巴赫") || ep2Blob.contains("控股权") || ep2Blob.contains("三亿") || ep2Blob.contains("红酒杯") || ep2Blob.contains("倒戈") || ep2Blob.contains("加密求助") || ep2Blob.contains("顾明轩"))
        assertTrue("Episode 3 should cover part 3", ep3Blob.contains("密室") || ep3Blob.contains("神秘大佬") || ep3Blob.contains("清算") || ep3Blob.contains("实验室") || ep3Blob.contains("二小姐") || ep3Blob.contains("面具"))
    }

    @Test
    fun `splitNovelIntoEpisodes clamps targetEpisodeCount to range 1 to 120`() = runTest {
        val novelText = buildLongNovelOver1200Chars()
        val offlineConfig = LlmModelConfig(apiKey = "", baseUrl = "")

        val singleEp = generator.splitNovelIntoEpisodes(
            config = offlineConfig,
            project = sampleProject(),
            novelText = novelText,
            targetEpisodeCount = 1
        )
        assertEquals(1, singleEp.size)
        assertEquals(1, singleEp.first().episode.episodeNumber)
        assertTrue(singleEp.first().shots.isNotEmpty())

        val zeroClamped = generator.splitNovelIntoEpisodes(
            config = offlineConfig,
            project = sampleProject(),
            novelText = novelText,
            targetEpisodeCount = 0
        )
        assertEquals(1, zeroClamped.size)

        val twentyFiveEps = generator.splitNovelIntoEpisodes(
            config = offlineConfig,
            project = sampleProject(),
            novelText = novelText,
            targetEpisodeCount = 25
        )
        assertEquals(25, twentyFiveEps.size)
        assertEquals((1..25).toList(), twentyFiveEps.map { it.episode.episodeNumber })

        val maxClamped = generator.splitNovelIntoEpisodes(
            config = offlineConfig,
            project = sampleProject(),
            novelText = novelText,
            targetEpisodeCount = 150
        )
        assertEquals(120, maxClamped.size)
        assertEquals((1..120).toList(), maxClamped.map { it.episode.episodeNumber })
        assertTrue(maxClamped.all { it.episode.title.isNotBlank() && it.episode.sourceNovelText.isNotBlank() && it.shots.isNotEmpty() })
    }

    @Test fun customTargetsSplitParagraphsAtSentencesAndRetainTheCompleteSource() = runTest {
        val config = LlmModelConfig(apiKey = "")
        val source = "甲走来。乙停下。".repeat(30) + "\n" + "丙回头。丁挥手。".repeat(30)
        for (count in listOf(1, 2, 3, 17, 120)) {
            val result = generator.splitNovelIntoEpisodes(config, sampleProject(), source, 1, targetShotCount = count).single()
            assertEquals(count, result.shots.size)
            assertEquals(source, result.shots.joinToString("") { it.narration })
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun pastedMultiChapterRequestUsesTheSpecifiedCountForEachChapter() = runTest {
        val source = "过桥。下雨。\n倾盆。撑伞。"
        repeat(2) {
            val json = """{"episodes":[{"shots":[{"sourceIds":["S001","S002"],"visualPrompt":"江畔"}]}]}"""
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":${kotlinx.serialization.json.JsonPrimitive(json)}}}]}"""))
        }
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val result = generator.splitNovelIntoEpisodes(config, sampleProject(), source, 2, targetShotCount = 1)
        assertEquals(listOf(1, 1), result.map { it.shots.size })
        assertEquals(2, server.requestCount)
        repeat(2) { assertTrue(server.takeRequest().body.readUtf8().contains("目标分镜数量：约 1 镜")) }
    }

    @Test
    fun `online split binds each request to the exact source and carries story memory`() = runTest {
        val source = "过桥。\n下雨。\n\n大雨倾盆。\n他撑开伞。"
        for (name in listOf("过桥", "撑伞")) {
            val json = """{"episodes":[{"title":"$name","hookEnding":"余韵$name","storyMemorySummary":"记忆$name","shots":[{"sourceIds":["S001","S002"],"visualPrompt":"画面$name"}]}]}"""
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":${kotlinx.serialization.json.JsonPrimitive(json)}}}]}"""))
        }
        val config = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "mock")
        val results = generator.splitNovelIntoEpisodes(config, sampleProject(), source, 2, firstEpisodeNumber = 4)
        assertEquals(source, results.joinToString("") { it.episode.sourceNovelText })
        assertEquals(listOf(4, 5), results.map { it.episode.episodeNumber })
        assertEquals(listOf("第4章：过桥。", "第5章：大雨倾盆。"), results.map { it.episode.title })
        assertTrue(results.first().episode.hookEnding.isEmpty())
        results.forEachIndexed { i, result ->
            assertTrue(result.usedRemoteLlm)
            val request = server.takeRequest().body.readUtf8()
            result.episode.sourceNovelText.lines().filter { it.isNotBlank() }.forEach { assertTrue(request.contains(it)) }
            assertFalse(request.contains("脚本扩写模式"))
            if (i == 0) assertFalse(request.contains("他撑开伞")) else assertTrue(request.contains("过桥。\\n下雨。") && !request.contains("记忆过桥"))
        }
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Server Error"))
        val failure = runCatching { generator.splitNovelIntoEpisodes(config, sampleProject(), source, 2) }
        assertTrue(failure.isFailure)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `offline scenery introduces neither people nor locations and cannot duplicate a short source`() = runTest {
        val config = LlmModelConfig(apiKey = "")
        val source = "月亮升起。荒山上空无一人。"
        val result = generator.splitNovelIntoEpisodes(config, sampleProject(), source, 1,
            sampleCharacters(), sampleScenes()).single()
        assertTrue(result.shots.all { it.characterIds.isEmpty() && it.sceneId.isEmpty() })
        assertTrue(result.shots.none { "出镜人物" in it.visualPrompt || "场景：" in it.visualPrompt })
        val emptyAssets = generator.splitNovelIntoEpisodes(config, sampleProject(), source, 1).single()
        assertTrue(emptyAssets.characters.isEmpty() && emptyAssets.scenes.isEmpty())
        assertTrue(runCatching { generator.splitNovelIntoEpisodes(config, sampleProject(), "月。", 3) }.isFailure)
    }
}
