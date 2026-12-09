package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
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
        generator = LlmScriptGenerator(HttpAdapterSupport(OkHttpClient()))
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
            defaultProviderId = "local_demo",
            llmConfig = LlmModelConfig(apiKey = "")
        )

        assertFalse(output.usedRemoteLlm)
        assertEquals(2, output.episodes.size)
        assertEquals(8, output.shots.size)
        assertTrue(output.shots.first().visualPrompt.contains("叶尘"))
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
        assertEquals(1, out.episodes.size)
        assertEquals("第1集：总裁门口亮黑卡", out.episodes.first().title)
        assertEquals(1, out.shots.size)
        assertEquals(listOf("c_ly"), out.shots.first().characterIds)
    }

    @Test
    fun `falls back to offline engine when remote llm returns empty episodes list`() = runTest {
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

        val out = generator.generateEpisodesAndShots(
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

        assertFalse(out.usedRemoteLlm)
        assertEquals(1, out.episodes.size)
        assertEquals(2, out.shots.size)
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
