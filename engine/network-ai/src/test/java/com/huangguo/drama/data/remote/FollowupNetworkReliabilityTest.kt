package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.time.Instant

class FollowupNetworkReliabilityTest {
    @Test fun boundedReaderAcceptsCrlfAndRejectsHugeUnterminatedLines() {
        BoundedSseReader(ByteArrayInputStream("data: ok\r\n\nend".toByteArray()), 8, 32).use {
            assertEquals("data: ok", it.readLine())
            assertEquals("", it.readLine())
            assertEquals("end", it.readLine())
            assertNull(it.readLine())
        }
        try {
            BoundedSseReader(ByteArrayInputStream("123456789".toByteArray()), 8, 100).use { it.readLine() }
            fail("oversized line was accepted")
        } catch (_: StreamSizeLimitException) { }
    }

    @Test fun boundedReaderCountsIgnoredLinesAgainstTotalLimit() {
        try {
            BoundedSseReader(ByteArrayInputStream(":x\n".repeat(5).toByteArray()), 8, 10).use { reader ->
                while (reader.readLine() != null) { }
            }
            fail("unbounded heartbeat stream was accepted")
        } catch (_: StreamSizeLimitException) { }
    }

    @Test fun retryAfterAcceptsHttpDatesAndClampsBothForms() {
        val now = Instant.parse("2026-12-18T00:00:00Z").toEpochMilli()
        assertEquals(30_000L, HttpAdapterSupport.parseRetryAfterMs("Fri, 18 Dec 2026 00:00:30 GMT", now))
        assertEquals(500L, HttpAdapterSupport.parseRetryAfterMs("Thu, 17 Dec 2026 00:00:00 GMT", now))
        assertEquals(60_000L, HttpAdapterSupport.parseRetryAfterMs("999999999999999999", now))
        assertNull(HttpAdapterSupport.parseRetryAfterMs("not a date", now))
    }

    @Test fun compactedViewSurvivesSerializationWithFullHistoryAndSessionIdentity() {
        val original = listOf(AgentChatMessage("u", AgentMessageRole.USER, "原文"))
        val reduced = listOf(AgentChatMessage("s", AgentMessageRole.SYSTEM, "摘要"))
        val state = AgentSessionState("session", messages = original,
            compactedContext = AgentContextView("session", original, reduced))
        val restored = Json.decodeFromString<AgentSessionState>(Json.encodeToString(state))
        assertEquals(original, restored.messages)
        assertEquals(state.compactedContext, restored.compactedContext)
        assertEquals("session", restored.compactedContext?.sessionId)
        assertNull(Json.decodeFromString<AgentSessionState>("{\"sessionId\":\"legacy\"}").compactedContext)
    }

    @Test fun skillStoreRejectsStaleVersionAndCreateCollision() {
        val dir = Files.createTempDirectory("skill-cas").toFile()
        try {
            val store = AgentSkillStore(dir)
            val first = store.saveSkill("custom", "标题", "说明", "第一版").getOrThrow()
            store.saveSkill("custom", "标题", "说明", "第二版").getOrThrow()
            assertTrue(store.saveSkill("custom", "标题", "说明", "陈旧覆盖", expectedExisting = first, enforceExpected = true).isFailure)
            assertTrue(store.saveSkill("custom", "标题", "说明", "创建碰撞", enforceExpected = true).isFailure)
            assertEquals("第二版", store.getSkill("custom")?.body)
        } finally { dir.deleteRecursively() }
    }

    @Test fun geminiStreamsTextThoughtsAndNativeFunctionSignature() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"你好\"}]}}]}\n\n" +
                "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"世界\"},{\"text\":\"思考\",\"thought\":true}]}}]}\n\n" +
                "data: {\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"load_skill\",\"args\":{\"name\":\"custom\"}},\"thoughtSignature\":\"signature\"}]}}]}\n\n"
            ))
            val client = NovelAgentClient(OkHttpClient(), maxRetries = 0, circuitBreaker = ProviderCircuitBreaker())
            val profile = AgentModelProfile("g", "Gemini", AgentProviderKind.GEMINI, server.url("/v1beta").toString(), "gemini-test", "key")
            val deltas = mutableListOf<String>()
            val turn = client.completeWithToolsStreaming(profile, "test-key", listOf(AgentLlmMessage("user", "你好")), emptyList(), deltas::add)
            assertEquals("你好世界", turn.content)
            assertEquals("思考", turn.reasoningContent)
            assertEquals(listOf("你好", "世界"), deltas)
            assertEquals("load_skill", turn.toolCalls.single().name)
            assertTrue(turn.nativeReplay.toString().contains("thoughtSignature"))
            val request = server.takeRequest()
            assertTrue(request.path.orEmpty().contains(":streamGenerateContent?alt=sse"))
            assertFalse(request.body.readUtf8().contains("\"stream\""))
            assertEquals("test-key", request.getHeader("x-goog-api-key"))
        }
    }

    @Test fun oversizedSseDoesNotFallbackToAnotherBillablePost() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody("data: " + "x".repeat(1024 * 1024 + 1)))
            val client = NovelAgentClient(OkHttpClient(), maxRetries = 0, circuitBreaker = ProviderCircuitBreaker())
            val profile = AgentModelProfile("o", "OpenAI", AgentProviderKind.OPENAI_COMPATIBLE, server.url("/v1").toString(), "model", "key")
            try {
                client.completeWithToolsStreaming(profile, "key", listOf(AgentLlmMessage("user", "test")), emptyList()) { }
                fail("oversized response accepted")
            } catch (_: AgentTransportExhaustedException) { }
            assertEquals(1, server.requestCount)
        }
    }
}
