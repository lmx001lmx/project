package com.huangguo.drama.agent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ComicVisionProtocolTest {
    private val target = "https://images.invalid/current.png"
    private val style = "https://images.invalid/style.png"
    private val client = NovelAgentClient(maxRetries = 0, circuitBreaker = null)
    private fun profile(server: MockWebServer, kind: AgentProviderKind) =
        AgentModelProfile("v", "vision", kind, server.url("/v1").toString(), "vision-model", "alias")

    private fun answer(text: String) = MockResponse().setBody(
        """{"choices":[{"message":{"content":${JsonPrimitive(text)}},"finish_reason":"stop"}]}"""
    )

    @Test fun styleUsesDistinctImagesAndRejectsIncompleteResponses() = runBlocking {
        MockWebServer().use { server ->
            val model = profile(server, AgentProviderKind.OPENAI_COMPATIBLE)
            val reply = """{"line":"细线","tone":"灰阶","texture":"局部网点","detail":"分层","avoid":"过曝"}"""
            server.enqueue(answer(reply))
            val prompt = client.extractComicStyle(model, "test", listOf(style, target, style))
            assertTrue(prompt.contains("线稿：细线") && prompt.contains("避免：过曝"))
            val request = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val parts = request.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
            assertEquals(listOf(style, target), parts.drop(1).map { it.jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content })
            server.enqueue(answer("{}"))
            assertTrue(runCatching { client.extractComicStyle(model, "test", listOf(style)) }.isFailure)
            assertTrue(runCatching { client.extractComicStyle(model, "test", emptyList()) }.isFailure)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun styleProfileParsesStructuredMetadataAndNormalizesAccents() = runBlocking {
        MockWebServer().use { server ->
            val model = profile(server, AgentProviderKind.OPENAI_COMPATIBLE)
            val reply = """
                {
                  "line": "细腻铅笔线条",
                  "tone": "柔和连续灰阶配局部青色点缀",
                  "texture": "细微纸纹",
                  "detail": "前景精细背景留白",
                  "avoid": "高饱和彩漫",
                  "negative_prompt": "full color, glossy 3d, neon",
                  "tone_profile": "GRAYSCALE_SPOT_COLOR",
                  "accent_palette_hex": ["62b1c7", "#C4516C", "invalid", "#62B1C7"],
                  "suggested_style_weight": 2.4,
                  "suggested_grain": 0.03,
                  "suggested_vignette": 0.14
                }
            """.trimIndent()
            server.enqueue(answer(reply))
            val draft = client.extractComicStyleProfile(model, "test", listOf(style))
            assertTrue(draft.prompt.contains("线稿：细腻铅笔线条"))
            assertEquals("full color, glossy 3d, neon", draft.negativePrompt)
            assertEquals("grayscale_spot_color", draft.toneProfile)
            assertEquals(listOf("#62B1C7", "#C4516C"), draft.accentPaletteHex)
            assertEquals(1.5f, draft.suggestedStyleWeight, 0.001f)
            assertEquals(0.03f, draft.suggestedGrain, 0.001f)
            assertEquals(0.14f, draft.suggestedVignette, 0.001f)
        }
    }

    @Test fun comparisonKeepsTargetFirstInOpenAiAndAnthropic() = runBlocking {
        MockWebServer().use { server ->
            val verdict = """{"passed":true,"score":94,"summary":"一致"}"""
            for (kind in listOf(AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.ANTHROPIC)) {
                val anthropic = kind == AgentProviderKind.ANTHROPIC
                server.enqueue(if (!anthropic) answer(verdict) else MockResponse().setBody(
                    """{"content":[{"type":"text","text":${JsonPrimitive(verdict)}}],"stop_reason":"end_turn"}"""))
                val result = client.compareComicImages(profile(server, kind), "test", target, "五官", listOf(style))
                assertTrue(result.passed)
                val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val content = body.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray
                assertEquals(listOf(target, style), content.drop(1).map {
                    it.jsonObject.getValue(if (anthropic) "source" else "image_url").jsonObject.getValue("url").jsonPrimitive.content
                })
            }
        }
    }

    @Test fun geminiUsesOrderedInlinePartsAndNoModelKeyOnDownloads() = runBlocking {
        MockWebServer().use { server ->
            val model = profile(server, AgentProviderKind.GEMINI)
            val images = listOf(1, 2).map { byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, it.toByte()) }
            images.forEach { server.enqueue(MockResponse().setBody(Buffer().write(it))) }
            val verdict = JsonPrimitive("""{"passed":true,"score":91}""")
            server.enqueue(MockResponse().setBody("""{"candidates":[{"content":{"parts":[{"text":$verdict}]},"finishReason":"STOP"}]}"""))
            val result = client.compareComicImages(model, "test", server.url("/first").toString(), "构图", listOf(server.url("/second").toString()))
            assertEquals(91, result.score)
            repeat(2) { assertNull(server.takeRequest().getHeader("x-goog-api-key")) }
            val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            val parts = body.getValue("contents").jsonArray.single().jsonObject.getValue("parts").jsonArray
            assertEquals(images.map { Base64.getEncoder().encodeToString(it) }, parts.drop(1).map {
                it.jsonObject.getValue("inlineData").jsonObject.getValue("data").jsonPrimitive.content
            })
        }
    }
}
