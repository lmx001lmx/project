package com.huangguo.drama.agent

import com.huangguo.drama.data.local.AndroidKeystoreCipher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgentThinkingAndProviderCatalogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val sampleMessages = listOf(
        AgentLlmMessage(role = "system", content = "你是影视导演 Agent。"),
        AgentLlmMessage(role = "user", content = "帮我规划前三集结构。")
    )

    @Test
    fun thinkingEffort_exposesFiveOrderedLevelsWithIncreasingBudgets() {
        assertEquals(
            listOf("low", "medium", "high", "xhigh", "max"),
            AgentThinkingEffort.entries.map { it.wireValue }
        )
        assertEquals(
            listOf("Low", "Medium", "High", "XHigh", "Max"),
            AgentThinkingEffort.entries.map { it.shortLabel }
        )
        assertEquals(
            AgentThinkingEffort.entries.map { it.budgetTokens },
            AgentThinkingEffort.entries.map { it.budgetTokens }.sorted()
        )
        assertEquals(AgentThinkingEffort.entries.size, AgentThinkingEffort.entries.map { it.budgetTokens }.distinct().size)
    }

    @Test
    fun legacyProfileJson_withoutThinkingFields_deserializesSafely() {
        val legacyJson = """
            {
              "id": "profile_legacy",
              "name": "DeepSeek Chat",
              "providerKind": "OPENAI_COMPATIBLE",
              "baseUrl": "https://api.deepseek.com/v1",
              "modelName": "deepseek-chat",
              "apiKeyAlias": "key_deepseek"
            }
        """.trimIndent()

        val decoded = json.decodeFromString<AgentModelProfile>(legacyJson)
        assertFalse(decoded.thinkingEnabled)
        assertEquals(AgentThinkingEffort.MEDIUM, decoded.thinkingEffort)
        assertTrue(decoded.supportsThinkingConfig)
        AgentProviderKind.entries.forEach { kind ->
            assertTrue(
                "思考控件不得按服务商或模型 ID 白名单隐藏：$kind",
                decoded.copy(providerKind = kind, modelName = "arbitrary/model-${kind.name}").supportsThinkingConfig
            )
        }
    }

    @Test
    fun customOpenAiCompatibleModel_exposesOptInThinkingWithoutEnablingIt() {
        val client = NovelAgentClient(httpClient = OkHttpClient())
        val profile = AgentModelProfile(
            id = "p_custom_gateway",
            name = "自定义中转",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://gateway.example.com/v1",
            modelName = "antigravity-bridge/gemini-4-hydrogen",
            apiKeyAlias = "key_gateway_test"
        )

        assertTrue(profile.supportsThinkingConfig)
        assertFalse(profile.thinkingEnabled)
        assertFalse(profile.usesReasoningChatProtocol)

        val disabledPayload = client.buildChatPayload(profile, sampleMessages, emptyList())
        assertNull(disabledPayload["reasoning_effort"])
        assertNotNull(disabledPayload["temperature"])
        assertNotNull(disabledPayload["max_tokens"])

        val enabledPayload = client.buildChatPayload(
            profile.copy(thinkingEnabled = true, thinkingEffort = AgentThinkingEffort.HIGH),
            sampleMessages,
            emptyList()
        )
        assertEquals("high", enabledPayload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)
        assertNotNull("普通兼容协议的其余参数不应被模型名猜测改变", enabledPayload["temperature"])
        assertNotNull(enabledPayload["max_tokens"])

        val unlimitedProfile = profile.copy(
            maxTokens = 0,
            thinkingEnabled = true,
            thinkingEffort = AgentThinkingEffort.HIGH
        )
        val unlimitedPayload = client.buildChatPayload(unlimitedProfile, sampleMessages, emptyList())
        assertNull(unlimitedPayload["max_tokens"])
        assertNull(unlimitedPayload["max_completion_tokens"])
        assertEquals("high", unlimitedPayload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)

        val largePayload = client.buildChatPayload(
            profile.copy(maxTokens = 1_000_000),
            sampleMessages,
            emptyList()
        )
        assertEquals(1_000_000, largePayload["max_tokens"]?.jsonPrimitive?.intOrNull)
    }

    @Test
    fun openAiChatPayload_thinkingLevels_officialVsProxy() {
        val client = NovelAgentClient(httpClient = OkHttpClient())

        // Disabled -> no reasoning_effort
        val disabledProfile = AgentModelProfile(
            id = "p_off",
            name = "OpenAI Off",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelName = "gpt-5",
            apiKeyAlias = "key_openai_test",
            thinkingEnabled = false,
            thinkingEffort = AgentThinkingEffort.HIGH
        )
        val disabledPayload = client.buildChatPayload(disabledProfile, sampleMessages, emptyList())
        assertNull(disabledPayload["reasoning_effort"])

        assertNull(disabledPayload["temperature"])
        assertNull(disabledPayload["max_tokens"])
        assertNotNull(disabledPayload["max_completion_tokens"])
        val unlimitedPayload = client.buildChatPayload(
            disabledProfile.copy(maxTokens = 0, thinkingEnabled = true),
            sampleMessages,
            emptyList()
        )
        assertNull(unlimitedPayload["max_tokens"])
        assertNull(unlimitedPayload["max_completion_tokens"])
        assertEquals("high", unlimitedPayload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)

        val officialMax = disabledProfile.copy(
            id = "p_official_max",
            thinkingEnabled = true,
            thinkingEffort = AgentThinkingEffort.MAX,
            maxTokens = 8192
        )
        val officialMaxPayload = client.buildChatPayload(officialMax, sampleMessages, emptyList())
        assertEquals("max", officialMaxPayload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)
        assertEquals(8192, officialMaxPayload["max_completion_tokens"]?.jsonPrimitive?.intOrNull)

        for (model in listOf("gpt-4o", "gpt-4.1", "gpt-5-chat-latest", "unknown-gateway-model")) {
            val regular = client.buildChatPayload(officialMax.copy(modelName = model), sampleMessages, emptyList())
            assertNotNull(regular["temperature"])
            assertNotNull(regular["max_tokens"])
            assertNull(regular["max_completion_tokens"])
            assertEquals("max", regular["reasoning_effort"]?.jsonPrimitive?.contentOrNull)
        }
        for (model in listOf("o4-mini", "o3", "gpt-5-mini", "openai/gpt-5")) {
            val reasoning = client.buildChatPayload(officialMax.copy(modelName = model), sampleMessages, emptyList())
            assertNotNull(reasoning["max_completion_tokens"])
            assertNull(reasoning["temperature"])
            assertNull(reasoning["max_tokens"])
        }

        val proxyMax = officialMax.copy(
            id = "p_proxy_max",
            baseUrl = "https://openrouter.ai/api/v1",
            modelName = "openai/gpt-5"
        )
        val proxyMaxPayload = client.buildChatPayload(proxyMax, sampleMessages, emptyList())
        assertEquals("max", proxyMaxPayload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)

        listOf(
            AgentThinkingEffort.LOW to "low",
            AgentThinkingEffort.MEDIUM to "medium",
            AgentThinkingEffort.HIGH to "high",
            AgentThinkingEffort.XHIGH to "xhigh",
            AgentThinkingEffort.MAX to "max"
        ).forEach { (effort, expectedWire) ->
            val p = officialMax.copy(thinkingEffort = effort)
            val payload = client.buildChatPayload(p, sampleMessages, emptyList())
            assertEquals(expectedWire, payload["reasoning_effort"]?.jsonPrimitive?.contentOrNull)
        }
    }

    @Test
    fun anthropicChatPayload_extendedThinking_omitsTemperatureWithoutOverridingMaxTokens() {
        val client = NovelAgentClient(httpClient = OkHttpClient())

        val offProfile = AgentModelProfile(
            id = "claude_off",
            name = "Claude Off",
            providerKind = AgentProviderKind.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            modelName = "claude-sonnet-4-5",
            apiKeyAlias = "key_claude_test",
            temperature = 0.3,
            maxTokens = 4096,
            thinkingEnabled = false
        )
        val offPayload = client.buildChatPayload(offProfile, sampleMessages, emptyList())
        assertNull(offPayload["thinking"])
        assertNotNull(offPayload["temperature"])

        AgentThinkingEffort.entries.forEach { effort ->
            val onProfile = offProfile.copy(
                id = "claude_${effort.name}",
                thinkingEnabled = true,
                thinkingEffort = effort,
                maxTokens = 4096
            )
            val onPayload = client.buildChatPayload(onProfile, sampleMessages, emptyList())
            val thinkingObj = onPayload["thinking"]?.jsonObject
            assertNotNull("Expected thinking object for $effort", thinkingObj)
            assertEquals("enabled", thinkingObj?.get("type")?.jsonPrimitive?.contentOrNull)
            assertEquals(effort.budgetTokens, thinkingObj?.get("budget_tokens")?.jsonPrimitive?.intOrNull)
            assertNull("Temperature must be omitted when Anthropic thinking is enabled", onPayload["temperature"])
            assertTrue("思考档位应保证 max_tokens > budget_tokens：$effort", (onPayload["max_tokens"]?.jsonPrimitive?.intOrNull ?: 0) >= 4096)
        }
        val unsetPayload = client.buildChatPayload(offProfile.copy(maxTokens = 0), sampleMessages, emptyList())
        assertEquals("Anthropic 协议要求 max_tokens，留空时使用协议默认值", 4096, unsetPayload["max_tokens"]?.jsonPrimitive?.intOrNull)

        AgentThinkingEffort.entries.forEach { effort ->
            val payload = client.buildChatPayload(
                offProfile.copy(maxTokens = 0, thinkingEnabled = true, thinkingEffort = effort),
                sampleMessages,
                emptyList()
            )
            val budget = payload["thinking"]?.jsonObject?.get("budget_tokens")?.jsonPrimitive?.intOrNull
            val maxTokens = payload["max_tokens"]?.jsonPrimitive?.intOrNull
            assertNotNull(maxTokens)
            assertTrue("留空时 Anthropic 自动值必须满足协议：$effort", maxTokens!! > budget!!)
        }
    }

    @Test
    fun geminiChatPayload_thinkingConfig_emitsBudgetAndIncludeThoughts() {
        val client = NovelAgentClient(httpClient = OkHttpClient())

        val baseProfile = AgentModelProfile(
            id = "gem_1",
            name = "Gemini 2.5 Pro",
            providerKind = AgentProviderKind.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com",
            modelName = "gemini-2.5-pro",
            apiKeyAlias = "key_gemini_test",
            thinkingEnabled = false
        )
        val offPayload = client.buildChatPayload(baseProfile, sampleMessages, emptyList())
        val offGenConfig = offPayload["generationConfig"]?.jsonObject
        assertNull(offGenConfig?.get("thinkingConfig"))

        AgentThinkingEffort.entries.forEach { effort ->
            val onPayload = client.buildChatPayload(
                baseProfile.copy(thinkingEnabled = true, thinkingEffort = effort),
                sampleMessages,
                emptyList()
            )
            assertEquals(8192, onPayload["generationConfig"]!!.jsonObject["maxOutputTokens"]!!.jsonPrimitive.intOrNull)
            val thinkingConfig = onPayload["generationConfig"]?.jsonObject?.get("thinkingConfig")?.jsonObject
            assertNotNull("Expected thinkingConfig for $effort", thinkingConfig)
            assertEquals(true, thinkingConfig?.get("includeThoughts")?.jsonPrimitive?.booleanOrNull)
            assertEquals(effort.budgetTokens, thinkingConfig?.get("thinkingBudget")?.jsonPrimitive?.intOrNull)
        }
        val unsetPayload = client.buildChatPayload(
            baseProfile.copy(maxTokens = 0, thinkingEnabled = true),
            sampleMessages,
            emptyList()
        )
        assertNull(unsetPayload["generationConfig"]?.jsonObject?.get("maxOutputTokens"))
    }

    @Test
    fun probeProviderModels_openAiAnthropicGeminiLocalAndSecretRedaction() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val client = NovelAgentClient(httpClient = OkHttpClient())

            // 1. LOCAL_BUILTIN instant ready
            val localRes = client.probeProviderModels(AgentProviderKind.LOCAL_BUILTIN, "", "")
            assertTrue(localRes.ok)
            assertTrue(localRes.models.isNotEmpty())

            // 2. OpenAI /v1/models
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"id":"gpt-5"},{"id":"deepseek-reasoner"},{"id":"gpt-5"}]}""")
            )
            val openAiRes = client.probeProviderModels(
                providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = "sk-test-1234567890"
            )
            assertTrue(openAiRes.ok)
            assertEquals(listOf("deepseek-reasoner", "gpt-5"), openAiRes.models)
            assertEquals("/v1/models", server.takeRequest().path)

            // 3. Gemini /v1beta/models strips "models/" prefix
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"models":[{"name":"models/gemini-2.5-pro"},{"name":"models/gemini-2.5-flash"}]}""")
            )
            val geminiRes = client.probeProviderModels(
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = server.url("/").toString(),
                apiKey = "AIzaTestKey123456"
            )
            assertTrue(geminiRes.ok)
            assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), geminiRes.models)
            assertEquals("/v1beta/models", server.takeRequest().path)

            server.enqueue(MockResponse().setBody("""{"data":[{"type":"model","id":"claude-sonnet-4-5"}]}"""))
            val claude = client.probeProviderModels(AgentProviderKind.ANTHROPIC, server.url("/v1/messages").toString(), "ant-test")
            assertEquals(listOf("claude-sonnet-4-5"), claude.models)
            val request = server.takeRequest()
            assertEquals("/v1/models", request.path)
            assertEquals("ant-test", request.getHeader("x-api-key"))
            assertNotNull(request.getHeader("anthropic-version"))
            val beforeUnsupported = server.requestCount
            assertFalse(client.probeProviderModels(AgentProviderKind.DASHSCOPE_WANX, server.url("/").toString(), "key").ok)
            assertEquals(beforeUnsupported, server.requestCount)
            for (body in listOf("<html>ok</html>", "{}", """{"data":[]}""", """{"data":[{"id":42}]}""",
                """{"error":"denied","data":[{"id":"fake"}]}""", """{"data":[{"id":"fake"}]}""" + " ".repeat(2097152))) {
                server.enqueue(MockResponse().setChunkedBody(body, 8192))
                assertFalse(client.probeProviderModels(AgentProviderKind.OPENAI_COMPATIBLE, server.url("/v1").toString(), "key").ok)
            }
            // HTTP 401 redacts secret key if echoed by upstream
            val leakedSecret = "sk-live-secret-999999999"
            server.enqueue(
                MockResponse()
                    .setResponseCode(401)
                    .setBody("""{"error":{"message":"Invalid token: $leakedSecret"}}""")
            )
            val failRes = client.probeProviderModels(
                providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                apiKey = leakedSecret
            )
            assertFalse(failRes.ok)
            assertFalse("Secret key must be redacted", failRes.message.contains(leakedSecret))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun providerPresets_requireExplicitThinkingOptIn() {
        for (preset in AgentProviderCatalog.PRESETS) {
            val profile = AgentProviderCatalog.buildTemplateProfileFromPreset(preset)
            assertFalse(preset.id, preset.defaultThinkingEnabled)
            assertFalse(preset.id, profile.thinkingEnabled)
            assertEquals(preset.id, 8192, profile.maxTokens)
        }
    }

    @Test
    fun providerCatalog_groupsConnectionsAndBuildsSiblingProfile() {
        assertTrue(AgentProviderCatalog.PRESETS.size >= 7)
        assertEquals(
            AgentProviderCatalog.PRESETS.size,
            AgentProviderCatalog.PRESETS.map { it.id }.distinct().size
        )

        val p1 = AgentModelProfile(
            id = "p1",
            name = "OpenRouter Claude",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1/",
            modelName = "anthropic/claude-sonnet-4",
            apiKeyAlias = "key_openrouter",
            thinkingEnabled = true,
            thinkingEffort = AgentThinkingEffort.HIGH
        )
        val p2 = AgentModelProfile(
            id = "p2",
            name = "OpenRouter Gemini",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1",
            modelName = "google/gemini-2.5-pro",
            apiKeyAlias = "key_openrouter"
        )
        val groups = AgentProviderCatalog.groupProfilesByConnection(
            profiles = listOf(p1, p2),
            configuredKeyAliases = setOf("key_openrouter")
        )
        assertEquals(1, groups.size)
        val group = groups.first()
        assertEquals(2, group.profiles.size)
        assertTrue(group.hasStoredKey)

        val sibling = AgentProviderCatalog.buildSiblingProfileForConnection(group)
        assertEquals("key_openrouter", sibling.apiKeyAlias)
        assertEquals(group.baseUrl, sibling.baseUrl)
        assertEquals(AgentProviderKind.OPENAI_COMPATIBLE, sibling.providerKind)
        assertFalse(sibling.thinkingEnabled)
        assertEquals(AgentThinkingEffort.MEDIUM, sibling.thinkingEffort)
    }

    @Test
    fun modelSlotStore_persistsThinkingModeAndEffortAcrossReload() = runBlocking {
        val dir = tempFolder.newFolder("slot_store_thinking")
        val testCipher = AndroidKeystoreCipher(allowPlaintextFallback = true)
        val store1 = AgentModelSlotStore(dir, cipher = testCipher)
        val profile = AgentModelProfile(
            id = "director_thinking_test",
            name = "Claude Thinking Max",
            providerKind = AgentProviderKind.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            modelName = "claude-sonnet-4-5",
            apiKeyAlias = "key_claude_test",
            thinkingEnabled = true,
            thinkingEffort = AgentThinkingEffort.MAX
        )
        store1.upsertProfile(profile, apiKey = "sk-ant-test-key")
        store1.assignSlot(AgentModelSlot.DIRECTOR, profile.id)

        val store2 = AgentModelSlotStore(dir, cipher = testCipher)
        val restored = store2.registryState.value.profileFor(AgentModelSlot.DIRECTOR)
        assertNotNull(restored)
        assertEquals(profile.id, restored?.id)
        assertTrue(restored?.thinkingEnabled == true)
        assertEquals(AgentThinkingEffort.MAX, restored?.thinkingEffort)

        store1.upsertProfile(profile.copy(thinkingEffort = AgentThinkingEffort.XHIGH), apiKey = null)
        assertEquals(
            AgentThinkingEffort.XHIGH,
            AgentModelSlotStore(dir, cipher = testCipher).registryState.value.profileFor(AgentModelSlot.DIRECTOR)?.thinkingEffort
        )
    }
}
