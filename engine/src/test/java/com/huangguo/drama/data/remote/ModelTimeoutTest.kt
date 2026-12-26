package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentLlmMessage
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlotStore
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.NovelAgentClient
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.extractScriptFinishReason
import com.huangguo.drama.data.local.SecretCipher
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ModelTimeoutTest {
    @Test fun generationHasIndependentIdleAndTotalLimitsWithoutChangingOrdinaryRequests() {
        val base = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS).build()
        val guarded = base.forModelSubmissions()
        val stream = guarded.withModelTimeouts(60, streaming = true)
        assertEquals(60_000, stream.readTimeoutMillis)
        assertEquals(1_800_000, stream.callTimeoutMillis)
        assertEquals(120_000, stream.writeTimeoutMillis)
        assertFalse(stream.retryOnConnectionFailure)
        assertSame(base.connectionPool, stream.connectionPool)
        assertSame(base.dispatcher, stream.dispatcher)
        assertEquals(120_000, base.callTimeoutMillis)
        val regular = guarded.withModelTimeouts(LlmModelConfig().timeoutSec, streaming = false)
        assertEquals(300_000, regular.readTimeoutMillis)
        assertEquals(600_000, regular.callTimeoutMillis)
        assertEquals(15_000, guarded.withModelTimeouts(0, false).readTimeoutMillis)
        val long = guarded.withModelTimeouts(Int.MAX_VALUE, false)
        assertEquals(1_800_000, long.readTimeoutMillis)
        assertTrue(long.callTimeoutMillis > long.readTimeoutMillis)
    }

    @Test fun storyboardCanOutliveSharedDeadlineAndStopsAtDone() = runBlocking {
        MockWebServer().use { server ->
            val payload = JsonPrimitive("""{"episodes":[{"shots":[{"visualPrompt":"山间晨雾"}]}]}""")
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                .setBodyDelay(200, TimeUnit.MILLISECONDS).setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":$payload}}]}\n\ndata: [DONE]\n\n" +
                        "event: error\ndata: {\"error\":\"after end\"}\n\n"
                ))
            val base = OkHttpClient.Builder().callTimeout(50, TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    assertEquals(950_000, chain.readTimeoutMillis())
                    assertEquals(1800L, TimeUnit.NANOSECONDS.toSeconds(chain.call().timeout().timeoutNanos()))
                    chain.proceed(chain.request())
                }.build()
            val result = LlmScriptGenerator(HttpAdapterSupport(base)).generateEpisodesAndShots(
                projectId = "test", title = "山", genre = DramaGenre.CYBER_SCI_FI, premise = "晨雾",
                characters = emptyList(), episodeCount = 1, shotsPerEpisode = 1, defaultProviderId = "test",
                llmConfig = LlmModelConfig(baseUrl = server.url("/v1").toString(), apiKey = "demo", timeoutSec = 950)
            )
            assertTrue(result.usedRemoteLlm)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun agentRespectsProfileForBothTransportsEvenWhenSharedReadTimeoutMatches() = runBlocking {
        MockWebServer().use { server ->
            val durations = mutableListOf<Long>()
            val base = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    assertEquals(60_000, chain.readTimeoutMillis())
                    durations.add(TimeUnit.NANOSECONDS.toSeconds(chain.call().timeout().timeoutNanos()))
                    chain.proceed(chain.request())
                }.build()
            repeat(2) { server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"ok"}}]}""")) }
            val agent = NovelAgentClient(base, maxRetries = 0, circuitBreaker = null)
            val profile = AgentModelProfile("p", "model", AgentProviderKind.OPENAI_COMPATIBLE,
                server.url("/v1").toString(), "model", "k", timeoutSec = 60)
            val messages = listOf(AgentLlmMessage("user", "test"))
            agent.completeWithTools(profile, "demo", messages, emptyList())
            agent.completeWithToolsStreaming(profile, "demo", messages, emptyList()) { }
            assertEquals(listOf(600L, 1800L), durations)
        }
    }

    @Test fun timeoutBeforeFirstDeltaDoesNotResubmitOrLeakCredentials() = runBlocking {
        val calls = AtomicInteger()
        val support = HttpAdapterSupport(OkHttpClient.Builder().addInterceptor {
            calls.incrementAndGet()
            throw SocketTimeoutException("timeout secret-value")
        }.build())
        val failure = runCatching {
            support.postJsonSseAssembled("https://example.invalid/v1", "{}", mapOf("Authorization" to "Bearer secret-value"),
                ScriptChatProtocol.OPENAI, 300)
        }.exceptionOrNull()
        assertTrue(failure is SocketTimeoutException)
        assertTrue(failure?.message.orEmpty().contains("超时"))
        assertFalse(failure?.message.orEmpty().contains("secret-value"))
        assertEquals(1, calls.get())
    }

    @Test fun cancellingAStalledStreamClosesTheCallWithoutRetry() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val support = HttpAdapterSupport(OkHttpClient())
            val endpoint = server.url("/").toString()
            val job = async(Dispatchers.IO) {
                support.postJsonSseAssembled(endpoint, "{}", protocol = ScriptChatProtocol.OPENAI, timeoutSec = 1800)
            }
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            withTimeout(3000) { job.cancelAndJoin() }
            assertTrue(job.isCancelled)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun gatewayTimeoutKeepsHttpStatusSeparateFromClientTimeout() {
        val support = HttpAdapterSupport(OkHttpClient())
        for (code in listOf(504, 524)) {
            val message = support.extractErrorMessage(HttpCallResult(code, false, "", null))
            assertTrue(message.contains("HTTP $code"))
            assertTrue(message.contains("网关"))
        }
    }

    @Test fun streamingPreservesOutputLimitInsteadOfReportingTimeoutOrSuccess() = runBlocking {
        MockWebServer().use { server ->
            val support = HttpAdapterSupport(OkHttpClient())
            for ((protocol, frames) in listOf(
                ScriptChatProtocol.OPENAI to listOf(
                    """{"choices":[{"delta":{"content":"partial"},"finish_reason":null}]}""",
                    """{"choices":[{"delta":{},"finish_reason":"length"}]}""", "[DONE]"),
                ScriptChatProtocol.ANTHROPIC to listOf(
                    """{"type":"content_block_delta","delta":{"type":"text_delta","text":"partial"}}""",
                    """{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""",
                    """{"type":"message_stop"}""")
            )) {
                server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
                    .setBody(frames.joinToString("") { "data: $it\n\n" }))
                val response = support.postJsonSseAssembled(server.url("/").toString(), "{}", protocol = protocol, timeoutSec = 300)
                assertEquals("length", extractScriptFinishReason(response.parsedJson as JsonObject, protocol))
            }
        }
    }

    @Test fun legacyDefaultIsUpgradedOnceAndNewExplicit120SurvivesRestart() = runBlocking {
        val dir = Files.createTempDirectory("timeout-upgrade").toFile()
        try {
            val cipher = object : SecretCipher {
                override fun encrypt(plainText: String) = error("unexpected encryption")
                override fun decrypt(cipherText: String) = error("unexpected decryption")
            }
            val profiles = listOf(120, 450).joinToString(",") { seconds ->
                """{"id":"p$seconds","name":"model","providerKind":"OPENAI_COMPATIBLE","baseUrl":"https://example.invalid","modelName":"demo","apiKeyAlias":"key$seconds","timeoutSec":$seconds}"""
            }
            dir.resolve(AgentModelSlotStore.REGISTRY_FILE_NAME).writeText("""{"schemaVersion":2,"registry":{"profiles":[$profiles]}}""")
            val store = AgentModelSlotStore(dir, cipher)
            val loaded = store.registryState.value.profiles
            assertEquals(listOf(300, 450), loaded.map { it.timeoutSec })
            store.upsertProfile(loaded.first().copy(timeoutSec = 120))
            val reopened = AgentModelSlotStore(dir, cipher)
            assertEquals(listOf(120, 450), reopened.registryState.value.profiles.map { it.timeoutSec })
        } finally {
            dir.deleteRecursively()
        }
    }
}
