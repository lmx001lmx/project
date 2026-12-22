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
