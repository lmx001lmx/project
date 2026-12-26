package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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
import java.util.concurrent.TimeUnit

class LlmScriptGeneratorTest {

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

    @Test
    fun `falls back to structured offline beat engine when api key blank`() = runTest {
        val output = generator.generateEpisodesAndShots(
            projectId = "p1",
            title = "战神归来",
            genre = DramaGenre.GOD_OF_WAR,
            premise = "龙王外卖员当众亮出黑金令",
            characters = listOf(
                CharacterAsset("c1", "p1", "叶尘", "男主", "冷峻青年", "黑色风衣")
            ),
            episodeCount = 2,
            shotsPerEpisode = 4,
            aspectRatio = "SQUARE_1_1",
            visualStyle = "淡彩线稿",
            defaultProviderId = "local_demo",
            llmConfig = LlmModelConfig(apiKey = "")
        )

        assertFalse(output.usedRemoteLlm)
        assertEquals(2, output.episodes.size)
        assertEquals(8, output.shots.size)
        assertTrue(output.shots.first().visualPrompt.contains("叶尘"))
        assertTrue(output.shots.all { it.visualPrompt.contains("1:1") && it.visualPrompt.contains("淡彩线稿") })
        assertTrue(output.characters.isEmpty())
        assertEquals(2, output.scenes.size)
        val sceneIds = output.scenes.map { it.id }.toSet()
        assertTrue(output.shots.all { it.sceneId in sceneIds })
    }

    @Test
    fun `offline beat engine auto generates characters and genre scenes when characters empty`() = runTest {
        val output = generator.generateEpisodesAndShots(
            projectId = "p_offline_auto",
            title = "顶楼契约",
            genre = DramaGenre.DOMINEERING_CEO,
            premise = "替嫁新娘当场撕毁婚书反杀全场",
            characters = emptyList(),
            episodeCount = 1,
            shotsPerEpisode = 4,
            defaultProviderId = "local_demo",
            llmConfig = LlmModelConfig(apiKey = "")
        )

        assertFalse(output.usedRemoteLlm)
        assertEquals(2, output.characters.size)
        assertTrue(output.characters.all { it.projectId == "p_offline_auto" && it.name.isNotBlank() })
        assertEquals(2, output.scenes.size)
        assertTrue(output.scenes.all { it.projectId == "p_offline_auto" && it.environmentPrompt.isNotBlank() })

        val charIds = output.characters.map { it.id }.toSet()
        val sceneIds = output.scenes.map { it.id }.toSet()
        assertTrue(output.shots.all { shot ->
            shot.sceneId in sceneIds && shot.characterIds.isNotEmpty() && shot.characterIds.all { it in charIds }
        })
    }

    @Test
    fun `parses remote openai compatible markdown fenced json storyboard`() = runTest {
        val mockReply = """
            ```json
            {
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：总裁门口亮黑卡",
                  "synopsis": "暴雨夜退婚反转",
                  "hookEnding": "大屏幕忽然亮起神秘徽章",
                  "shots": [
                    {
                      "scale": "ECU",
                      "camera": "PUSH_IN",
                      "characterName": "林渊",
                      "visualPrompt": "林渊眼神冷冽抬眸，金色霓虹映照侧脸",
                      "dialogue": "「游戏现在开始。」",
                      "emotionMood": "强反转",
                      "durationSeconds": 5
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
                    "content": ${kotlinx.serialization.json.JsonPrimitive(mockReply)}
                  }
                }
              ]
            }
        """.trimIndent()

        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedChatResponse))

        val out = generator.generateEpisodesAndShots(
            projectId = "p2",
            title = "赛博赘婿",
            genre = DramaGenre.CYBER_SCI_FI,
            premise = "觉醒算力密钥",
            aspectRatio = "4:3",
            visualStyle = "水墨漫画",
            characters = listOf(
                CharacterAsset("c_ly", "p2", "林渊", "男主", "俊朗冷峻", "黑金风衣"),
                CharacterAsset("c_blank", "p2", "", "空名角色", "", "")
            ),
            episodeCount = 1,
            shotsPerEpisode = 1,
            defaultProviderId = "seedance",
            llmConfig = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-test-llm"
            )
        )

        assertTrue(out.usedRemoteLlm)
        val body = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8()
        assertTrue(body.contains("4:3"))
        assertTrue(body.contains("水墨漫画"))
        assertTrue(body.contains("漫画分镜"))
        listOf("16:9", "视频", "真人实拍", "voiceId", "voiceStyle", "camera", "durationSeconds").forEach {
            assertFalse(it, body.contains(it))
        }
        assertEquals(1, out.episodes.size)
        assertEquals("第1集：总裁门口亮黑卡", out.episodes.first().title)
        assertEquals(1, out.shots.size)
        assertEquals(listOf("c_ly"), out.shots.first().characterIds)
    }

    @Test
    fun `explicit novel adaptation mode extracts characters scenes and deduplicates existing characters`() = runTest {
        val longNovelChapter = """
            暴雨倾盆，天穹大厦门口霓虹倒影破碎。林渊穿着湿透的外卖服站在旋转门前，手里紧攥着一枚刻有龙纹的黑金令牌。
            宴会厅内，苏晚正被顾明轩逼着签下股权转让协议，全场宾客冷嘲热讽：「一个送外卖的废物，也配踏进顶层水晶宴会大厅？」
            林渊推开大门，水珠从下颌滑落，冷声开口：「三分钟内，顾氏集团所有资产归零，现在开始倒计时。」
        """.trimIndent()
        assertTrue(longNovelChapter.length >= 120)

        val mockReply = """
            {
              "characters": [
                {
                  "name": "林渊",
                  "roleTag": "男主",
                  "appearancePrompt": "冷峻青年",
                  "voiceStyle": "磁性低沉青年音",
                  "voiceId": "zh_male_calm"
                },
                {
                  "name": "苏晚",
                  "roleTag": "女主",
                  "appearancePrompt": "24岁清冷倔强千金",
                  "wardrobePrompt": "白色高定长裙",
                  "voiceStyle": "清冷御姐女声",
                  "voiceId": "zh_female_cold"
                }
              ],
              "scenes": [
                {
                  "name": "天穹大厦门口",
                  "environmentPrompt": "暴雨中的摩天大楼正门与霓虹地面倒影",
                  "lightingStyle": "冷青雨夜与暖金门廊强对比"
                },
                {
                  "name": "顶层水晶宴会大厅",
                  "environmentPrompt": "挑高水晶吊灯奢华宴会厅与长桌舞台",
                  "lightingStyle": "高奢暖金主光"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1集：暴雨黑金令",
                  "synopsis": "林渊亮牌逆转股权逼宫",
                  "hookEnding": "全场手机同时弹出顾氏破产推送",
                  "shots": [
                    {
                      "sourceIds": ["S001", "S002"],
                      "scale": "ECU",
                      "camera": "PUSH_IN",
                      "characterName": "林渊",
                      "sceneName": "天穹大厦门口",
                      "visualPrompt": "林渊推开旋转门，黑金令牌反射冷光",
                      "dialogue": "「三分钟内，顾氏集团所有资产归零。」",
                      "emotionMood": "黄金钩子",
                      "durationSeconds": 5
                    },
                    {
                      "sourceIds": ["S003", "S004"],
                      "scale": "CU",
                      "camera": "ORBIT",
                      "characterName": "苏晚",
                      "sceneName": "顶层水晶宴会大厅",
                      "visualPrompt": "苏晚震惊抬头望向门口，手中钢笔滑落",
                      "dialogue": "「你到底是什么人？」",
                      "emotionMood": "强反转",
                      "durationSeconds": 6
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val wrappedChatResponse = """
            {
              "choices": [
                {
                  "message": {
                    "content": ${kotlinx.serialization.json.JsonPrimitive(mockReply)}
                  }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedChatResponse))

        val existingLead = CharacterAsset(
            id = "c_existing_ly",
            projectId = "p_novel",
            name = "林渊",
            roleTag = "男主",
            appearancePrompt = "已有冷峻定妆",
            wardrobePrompt = "黑色战神风衣"
        )

        val out = generator.adaptNovelChapterFaithfully(
            project = DramaProject("p_novel", "天穹龙主", DramaGenre.GOD_OF_WAR, ""),
            chapterNumber = 1,
            chapterTitle = "暴雨",
            chapterText = longNovelChapter,
            existingCharacters = listOf(existingLead),
            targetShotCount = 2,
            config = LlmModelConfig(
                baseUrl = server.url("/v1").toString(),
                modelName = "deepseek-chat",
                apiKey = "sk-test-novel"
            )
        )

        val reqBody = server.takeRequest().body.readUtf8()
        assertTrue(reqBody.contains("原著"))
        assertEquals(longNovelChapter, out.episode.sourceNovelText)
        assertTrue(reqBody.contains("sceneName"))

        assertTrue(out.usedRemoteLlm)
        assertEquals(2, out.characters.size)
        val lyChar = out.characters.first { it.name == "林渊" }
        val swChar = out.characters.first { it.name == "苏晚" }
        assertEquals("c_existing_ly", lyChar.id)
        assertTrue(swChar.id.startsWith("char_"))
        assertTrue(swChar.name.isNotBlank())

        assertEquals(2, out.scenes.size)
        val doorScene = out.scenes.first { it.name == "天穹大厦门口" }
        val hallScene = out.scenes.first { it.name == "顶层水晶宴会大厅" }

        assertEquals(2, out.shots.size)
        assertEquals(doorScene.id, out.shots[0].sceneId)
        assertEquals(listOf("c_existing_ly"), out.shots[0].characterIds)
        assertEquals(hallScene.id, out.shots[1].sceneId)
        assertEquals(listOf(swChar.id), out.shots[1].characterIds)
    }

    @Test
    fun `rejects remote empty episodes without fabricating offline work`() = runTest {
        val emptyBundleJson = """{"episodes":[]}"""
        val wrappedChatResponse = """
            {
              "choices": [
                {
                  "message": {
                    "content": ${kotlinx.serialization.json.JsonPrimitive(emptyBundleJson)}
                  }
                }
              ]
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(200).setBody(wrappedChatResponse))

        val error = runCatching {
            generator.generateEpisodesAndShots(
                projectId = "p3",
                title = "空集回退测试",
                genre = DramaGenre.DOMINEERING_CEO,
                premise = "反转开局",
                characters = emptyList(),
                episodeCount = 1,
                shotsPerEpisode = 2,
                defaultProviderId = "local_demo",
                llmConfig = LlmModelConfig(
                    baseUrl = server.url("/v1").toString(),
                    modelName = "deepseek-chat",
                    apiKey = "sk-test-llm"
                )
            )
        }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `propagates CancellationException instead of falling back to offline script`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBodyDelay(5, TimeUnit.SECONDS)
                .setBody("""{"choices":[{"message":{"content":"{}"}}]}""")
        )

        val deferred = async {
            generator.generateEpisodesAndShots(
                projectId = "p4",
                title = "取消传播测试",
                genre = DramaGenre.ANCIENT_MYSTERY,
                premise = "测试协程取消",
                characters = emptyList(),
                episodeCount = 1,
                shotsPerEpisode = 2,
                defaultProviderId = "local_demo",
                llmConfig = LlmModelConfig(
                    baseUrl = server.url("/v1").toString(),
                    modelName = "deepseek-chat",
                    apiKey = "sk-test-llm"
                )
            )
        }

        delay(50)
        deferred.cancel()
        try {
            deferred.await()
            fail("Expected CancellationException to be propagated")
        } catch (_: CancellationException) {
            // Expected
        }
    }
}
