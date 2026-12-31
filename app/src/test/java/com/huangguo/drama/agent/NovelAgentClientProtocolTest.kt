package com.huangguo.drama.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(application = android.app.Application::class, sdk = [34])
class NovelAgentClientProtocolTest {

    @Test fun visionObservationsSeparateMissingValuesFromExplicitLowIntensity() {
        val client = NovelAgentClient(httpClient = OkHttpClient())
        val report = client.parseVisionInspectionResult("""{"passed":true,"score":95,"observed_states":[
            {"character_name":"林","pose":"站立"},
            {"name":"王","emotion_intensity":1,"dishevelment":"messy"},
            {"characterName":"张","emotionIntensity":99,"dishevelment":"unknown"}
        ]}""")
        assertEquals(3, report.observedStates.size)
        val (first, second, third) = report.observedStates
        assertFalse(first.emotionIntensityReported)
        assertEquals("INHERITED", first.wardrobeSource)
        assertTrue(second.emotionIntensityReported)
        assertEquals(1, second.emotionIntensity)
        assertEquals("MESSY", second.dishevelment)
        assertEquals("OBSERVED", second.wardrobeSource)
        assertFalse(third.emotionIntensityReported)
        assertEquals("", third.dishevelment)
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val sampleToolSpec = AgentToolSpec(
        name = "adapt_chapter_storyboard",
        displayTitle = "改编章节分镜",
        description = "将指定章节改编为 16:9 电影分镜脚本",
        parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "chapter_number": {
                  "type": "integer",
                  "description": "章节序号"
                }
              },
              "required": ["chapter_number"],
              "additionalProperties": false
            }
        """.trimIndent()
    )

    private val sampleConversation = listOf(
        AgentLlmMessage(role = "system", content = "你是影视导演 Agent。"),
        AgentLlmMessage(role = "user", content = "请帮我改编第 1 章分镜。"),
        AgentLlmMessage(
            role = "assistant",
            content = "我先调用分镜改编工具。",
            toolCalls = listOf(
                AgentLlmToolCall(
                    id = "call_001",
                    name = "adapt_chapter_storyboard",
                    argumentsJson = """{"chapter_number":1}"""
                )
            )
        ),
        AgentLlmMessage(
            role = "tool",
            toolCallId = "call_001",
            name = "adapt_chapter_storyboard",
            content = """{"status":"ok","shot_count":12}"""
        )
    )

    @Test
    fun nativeSignaturesSurviveSessionSerializationAndSecondToolResultPost() = runBlocking {
        for (provider in listOf(AgentProviderKind.ANTHROPIC, AgentProviderKind.GEMINI)) {
            val anthropic = provider == AgentProviderKind.ANTHROPIC
            val blocks = if (anthropic) """[{"type":"thinking","thinking":"analysis","signature":"sig-A"},
                {"type":"redacted_thinking","data":"opaque"},{"type":"text","text":"plan"},
                {"type":"tool_use","id":"call-A","name":"adapt_chapter_storyboard","input":{"chapter_number":1}}]"""
            else """[{"thought":true,"text":"analysis","thoughtSignature":"sig-B"},{"text":"plan"},
                {"functionCall":{"name":"adapt_chapter_storyboard","args":{"chapter_number":1},"id":"call-A"},"thoughtSignature":"sig-C"}]"""
            val first = if (anthropic) """{"content":$blocks,"stop_reason":"tool_use"}"""
                else """{"candidates":[{"content":{"role":"model","parts":$blocks}}]}"""
            val last = if (anthropic) """{"content":[{"type":"text","text":"done"}]}"""
                else """{"candidates":[{"content":{"parts":[{"text":"done"}]}}]}"""
            val server = MockWebServer()
            server.start()
            try {
                server.enqueue(MockResponse().setBody(first))
                server.enqueue(MockResponse().setBody(last))
                val client = NovelAgentClient(OkHttpClient())
                val profile = AgentModelProfile("native", "native", provider, server.url("/").toString(),
                    if (anthropic) "claude-sonnet-4-5" else "gemini-2.5-pro", "k", thinkingEnabled = true)
                val initial = sampleConversation.take(2)
                val turn = client.completeWithTools(profile, "test-key", initial, listOf(sampleToolSpec))
                assertEquals("plan", turn.content)
                val call = turn.toolCalls.single()
                val replay = json.decodeFromString(AgentNativeReplay.serializer(),
                    json.encodeToString(AgentNativeReplay.serializer(), requireNotNull(turn.nativeReplay)))
                val history = initial + AgentLlmMessage("assistant", turn.content, turn.toolCalls, nativeReplay = replay) +
                    AgentLlmMessage("tool", """{"ok":true}""", toolCallId = call.id, name = call.name)
                assertEquals("done", client.completeWithTools(profile, "test-key", history, listOf(sampleToolSpec)).content)
                server.takeRequest()
                val body = json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
                val messages = body[if (anthropic) "messages" else "contents"]!!.jsonArray
                val field = if (anthropic) "content" else "parts"
                assertEquals(json.parseToJsonElement(blocks), messages[1].jsonObject[field])
                val result = messages[2].jsonObject[field]!!.jsonArray.single().jsonObject
                assertEquals(JsonPrimitive("call-A"), if (anthropic) result["tool_use_id"] else result["functionResponse"]!!.jsonObject["id"])
            } finally { server.shutdown() }
        }
    }

    @Test
    fun reasoningReplayOnlyReturnsToTheSameToolConnection() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"tool_calls","message":{
                "reasoning_content":"opaque-test-field","tool_calls":[{"id":"first","type":"function",
                "function":{"name":"adapt_chapter_storyboard","arguments":"{}"}}]}}]}"""))
            val client = NovelAgentClient(maxRetries = 0)
            val profile = AgentModelProfile("director", "test", AgentProviderKind.OPENAI_COMPATIBLE,
                server.url("/v1").toString(), "proxy/custom-reasoner", "alias")
            val turn = client.completeWithTools(profile, "test", sampleConversation.take(2), listOf(sampleToolSpec))
            val assistant = AgentLlmMessage("assistant", turn.content, turn.toolCalls, nativeReplay = turn.nativeReplay)
            assertEquals(JsonPrimitive("opaque-test-field"), client.encodeMessage(assistant, profile)["reasoning_content"])
            for (other in listOf(profile.copy(apiKeyAlias = "other"), profile.copy(baseUrl = server.url("/other").toString()),
                profile.copy(modelName = "gpt-4o"))) {
                assertNull(client.encodeMessage(assistant, other)["reasoning_content"])
            }
            assertNull(client.encodeMessage(assistant.copy(toolCalls = emptyList()), profile)["reasoning_content"])
        } finally { server.shutdown() }
    }

    @Test
    fun anthropicDisablesThinkingForToolHistoryWithoutNativeSignature() {
        val client = NovelAgentClient()
        val profile = AgentModelProfile("director", "test", AgentProviderKind.ANTHROPIC,
            "https://example.com", "claude-sonnet-4-5", "alias", thinkingEnabled = true)
        val payload = client.buildChatPayload(profile, sampleConversation, listOf(sampleToolSpec))
        assertNull(payload["thinking"])
        assertTrue(profile.thinkingEnabled)
        assertTrue(client.buildChatPayload(profile, sampleConversation.take(2), listOf(sampleToolSpec)).containsKey("thinking"))
        val messages = payload.getValue("messages").jsonArray
        assertEquals("tool_use", messages[1].jsonObject.getValue("content").jsonArray.last().jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals("tool_result", messages[2].jsonObject.getValue("content").jsonArray.single().jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun geminiSkipsBlankConversationTurnsWithoutDroppingToolResults() {
        val client = NovelAgentClient()
        val profile = AgentModelProfile("director", "test", AgentProviderKind.GEMINI,
            "https://example.com", "gemini-2.5-pro", "alias")
        val original = client.buildChatPayload(profile, sampleConversation, listOf(sampleToolSpec))
        val padded = listOf(AgentLlmMessage("user", " \n"), AgentLlmMessage("assistant", "")) +
            sampleConversation + AgentLlmMessage("user", null)
        assertEquals(original, client.buildChatPayload(profile, padded, listOf(sampleToolSpec)))
    }

    @Test
    fun openAiCompatible_buildsRequestAndParsesToolCalls() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """
                        {
                          "choices": [
                            {
                              "finish_reason": "tool_calls",
                              "message": {
                                "role": "assistant",
                                "content": "准备生成关键帧。",
                                "reasoning_content": "先确认分镜已完成。",
                                "tool_calls": [
                                  {
                                    "id": "call_oa_99",
                                    "type": "function",
                                    "function": {
                                      "name": "generate_chapter_keyframes",
                                      "arguments": "{\"chapter_number\":1}"
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
            )

            val client = NovelAgentClient(maxRetries = 0, baseRetryDelayMs = 10L)
            val profile = AgentModelProfile(
                id = "p_openai",
                name = "OpenAI",
                providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                modelName = "gpt-4o",
                apiKeyAlias = "k"
            )

            val result = client.completeWithTools(
                profile = profile,
                apiKey = "sk-openai-123",
                messages = sampleConversation,
                tools = listOf(sampleToolSpec)
            )

            val recorded = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("/v1/chat/completions", recorded?.path)
            assertEquals("Bearer sk-openai-123", recorded?.getHeader("Authorization"))

            val reqJson = json.parseToJsonElement(recorded?.body?.readUtf8().orEmpty()) as JsonObject
            assertEquals("gpt-4o", (reqJson["model"] as? JsonPrimitive)?.contentOrNull)
            assertEquals("auto", (reqJson["tool_choice"] as? JsonPrimitive)?.contentOrNull)
            val toolsArr = reqJson["tools"] as JsonArray
            assertEquals(1, toolsArr.size)
            val firstTool = toolsArr[0] as JsonObject
            assertEquals("function", (firstTool["type"] as? JsonPrimitive)?.contentOrNull)

            assertEquals("准备生成关键帧。", result.content)
            assertEquals("先确认分镜已完成。", result.reasoningContent)
            assertEquals("tool_calls", result.finishReason)
            assertEquals(1, result.toolCalls.size)
            assertEquals("call_oa_99", result.toolCalls[0].id)
            assertEquals("generate_chapter_keyframes", result.toolCalls[0].name)
            assertEquals("""{"chapter_number":1}""", result.toolCalls[0].argumentsJson)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun anthropic_endpointNormalization_avoidsDuplicateV1() {
        val client = NovelAgentClient()
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            client.resolveAnthropicMessagesEndpoint("https://api.anthropic.com")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            client.resolveAnthropicMessagesEndpoint("https://api.anthropic.com/")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            client.resolveAnthropicMessagesEndpoint("https://api.anthropic.com/v1")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            client.resolveAnthropicMessagesEndpoint("https://api.anthropic.com/v1/")
        )
        assertEquals(
            "https://api.anthropic.com/v1/messages",
            client.resolveAnthropicMessagesEndpoint("https://api.anthropic.com/v1/messages")
        )
    }

    @Test
    fun anthropic_buildsNativePayloadAndParsesThinkingAndToolUse() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """
                        {
                          "id": "msg_01",
                          "type": "message",
                          "role": "assistant",
                          "stop_reason": "tool_use",
                          "content": [
                            {
                              "type": "thinking",
                              "thinking": "分析章节节奏与机位。"
                            },
                            {
                              "type": "text",
                              "text": "开始调用分镜脚本工具。"
                            },
                            {
                              "type": "tool_use",
                              "id": "toolu_abc123",
                              "name": "adapt_chapter_storyboard",
                              "input": {
                                "chapter_number": 1
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
            )

            val client = NovelAgentClient(maxRetries = 0, baseRetryDelayMs = 10L)
            val profile = AgentModelProfile(
                id = "p_claude",
                name = "Claude",
                providerKind = AgentProviderKind.ANTHROPIC,
                baseUrl = server.url("/v1").toString(),
                modelName = "claude-sonnet-4-20250514",
                apiKeyAlias = "k"
            )

            val result = client.completeWithTools(
                profile = profile,
                apiKey = "sk-ant-999",
                messages = sampleConversation,
                tools = listOf(sampleToolSpec)
            )

            val recorded = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("/v1/messages", recorded?.path)
            assertEquals("sk-ant-999", recorded?.getHeader("x-api-key"))
            assertEquals("2023-06-01", recorded?.getHeader("anthropic-version"))
            assertNull(recorded?.getHeader("Authorization"))

            val reqJson = json.parseToJsonElement(recorded?.body?.readUtf8().orEmpty()) as JsonObject
            assertEquals("你是影视导演 Agent。", (reqJson["system"] as? JsonPrimitive)?.contentOrNull)
            val toolsArr = reqJson["tools"] as JsonArray
            val toolObj = toolsArr[0] as JsonObject
            assertEquals("adapt_chapter_storyboard", (toolObj["name"] as? JsonPrimitive)?.contentOrNull)
            assertTrue(toolObj["input_schema"] is JsonObject)

            val messagesArr = reqJson["messages"] as JsonArray
            assertEquals(3, messagesArr.size)
            val assistantMsg = messagesArr[1] as JsonObject
            val assistantBlocks = assistantMsg["content"] as JsonArray
            assertTrue(
                assistantBlocks.any { block ->
                    ((block as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "tool_use"
                }
            )
            val toolResultMsg = messagesArr[2] as JsonObject
            assertEquals("user", (toolResultMsg["role"] as? JsonPrimitive)?.contentOrNull)
            val toolResultBlock = (toolResultMsg["content"] as JsonArray)[0] as JsonObject
            assertEquals("tool_result", (toolResultBlock["type"] as? JsonPrimitive)?.contentOrNull)
            assertEquals("call_001", (toolResultBlock["tool_use_id"] as? JsonPrimitive)?.contentOrNull)

            assertEquals("开始调用分镜脚本工具。", result.content)
            assertEquals("分析章节节奏与机位。", result.reasoningContent)
            assertEquals("tool_use", result.finishReason)
            assertEquals(1, result.toolCalls.size)
            assertEquals("toolu_abc123", result.toolCalls[0].id)
            assertEquals("adapt_chapter_storyboard", result.toolCalls[0].name)
            assertEquals("""{"chapter_number":1}""", result.toolCalls[0].argumentsJson)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun gemini_endpointNormalization_handlesBaseAndFullUrls() {
        val client = NovelAgentClient()
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
            client.resolveGeminiGenerateContentEndpoint(
                "https://generativelanguage.googleapis.com",
                "gemini-2.5-pro"
            )
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
            client.resolveGeminiGenerateContentEndpoint(
                "https://generativelanguage.googleapis.com/v1beta",
                "gemini-2.5-pro"
            )
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
            client.resolveGeminiGenerateContentEndpoint(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro",
                "gemini-2.5-pro"
            )
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
            client.resolveGeminiGenerateContentEndpoint(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:generateContent",
                "gemini-2.5-pro"
            )
        )
    }

    @Test
    fun gemini_buildsNativePayloadAndParsesThoughtAndFunctionCall() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "application/json")
                    .setBody(
                        """
                        {
                          "candidates": [
                            {
                              "finishReason": "STOP",
                              "content": {
                                "role": "model",
                                "parts": [
                                  {
                                    "thought": true,
                                    "text": "先评估原著情绪基调。"
                                  },
                                  {
                                    "text": "我已准备好执行第 1 章改编。"
                                  },
                                  {
                                    "functionCall": {
                                      "name": "adapt_chapter_storyboard",
                                      "args": {
                                        "chapter_number": 1
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
            )

            val client = NovelAgentClient(maxRetries = 0, baseRetryDelayMs = 10L)
            val profile = AgentModelProfile(
                id = "p_gemini",
                name = "Gemini",
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = server.url("").toString().trimEnd('/'),
                modelName = "gemini-2.5-pro",
                apiKeyAlias = "k"
            )

            val messagesWithoutToolName = listOf(
                AgentLlmMessage(role = "system", content = "你是总控导演。"),
                AgentLlmMessage(role = "user", content = "改编第 1 章。"),
                AgentLlmMessage(
                    role = "assistant",
                    content = "正在调用工具。",
                    toolCalls = listOf(
                        AgentLlmToolCall(
                            id = "g_call_1",
                            name = "adapt_chapter_storyboard",
                            argumentsJson = """{"chapter_number":1}"""
                        )
                    )
                ),
                AgentLlmMessage(
                    role = "tool",
                    toolCallId = "g_call_1",
                    content = "纯文本工具输出"
                )
            )

            val result = client.completeWithTools(
                profile = profile,
                apiKey = "AIza-test-key",
                messages = messagesWithoutToolName,
                tools = listOf(sampleToolSpec)
            )

            val recorded = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(recorded)
            assertEquals("/v1beta/models/gemini-2.5-pro:generateContent", recorded?.path)
            assertEquals("AIza-test-key", recorded?.getHeader("x-goog-api-key"))
            assertNull(recorded?.getHeader("Authorization"))

            val reqJson = json.parseToJsonElement(recorded?.body?.readUtf8().orEmpty()) as JsonObject
            val sysInst = reqJson["systemInstruction"] as JsonObject
            val sysText = (((sysInst["parts"] as JsonArray)[0] as JsonObject)["text"] as? JsonPrimitive)?.contentOrNull
            assertEquals("你是总控导演。", sysText)

            val toolsArr = reqJson["tools"] as JsonArray
            val fnDecls = (toolsArr[0] as JsonObject)["functionDeclarations"] as JsonArray
            val decl = fnDecls[0] as JsonObject
            assertEquals("adapt_chapter_storyboard", (decl["name"] as? JsonPrimitive)?.contentOrNull)
            val paramsObj = decl["parameters"] as JsonObject
            assertFalse("additionalProperties should be stripped for Gemini", paramsObj.containsKey("additionalProperties"))

            val contentsArr = reqJson["contents"] as JsonArray
            assertEquals(3, contentsArr.size)
            val toolRespParts = (contentsArr[2] as JsonObject)["parts"] as JsonArray
            val fnResp = (toolRespParts[0] as JsonObject)["functionResponse"] as JsonObject
            assertEquals("adapt_chapter_storyboard", (fnResp["name"] as? JsonPrimitive)?.contentOrNull)
            val respObj = fnResp["response"] as JsonObject
            assertEquals("纯文本工具输出", (respObj["result"] as? JsonPrimitive)?.contentOrNull)

            assertEquals("我已准备好执行第 1 章改编。", result.content)
            assertEquals("先评估原著情绪基调。", result.reasoningContent)
            assertEquals("STOP", result.finishReason)
            assertEquals(1, result.toolCalls.size)
            assertEquals("adapt_chapter_storyboard", result.toolCalls[0].name)
            assertEquals("""{"chapter_number":1}""", result.toolCalls[0].argumentsJson)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun malformedJson_doesNotThrowPrimitiveCastExceptions() {
        val client = NovelAgentClient()

        // Vision response where score/passed/summary/issues contain nested objects/arrays instead of primitives
        val malformedVisionJson = """
            ```json
            {
              "passed": {"unexpected": true},
              "score": [99],
              "summary": {"zh": "对象类型摘要"},
              "issues": [
                {"message": "人物手指多出一条"},
                ["nested_array"],
                null,
                "背景光影略暗"
              ]
            }
            ```
        """.trimIndent()
        val visionResult = client.parseVisionInspectionResult(malformedVisionJson)
        assertFalse(visionResult.passed)
        assertTrue(visionResult.reviewError)
        assertEquals(0, visionResult.score)
        listOf("{}", "无法审核", """{"score":99,"passed":"true"}""").forEach {
            assertTrue(client.parseVisionInspectionResult(it).reviewError)
        }
        assertTrue(client.parseVisionInspectionResult("""{"score":93,"passed":true}""").passed)
        assertEquals(listOf("人物手指多出一条", "背景光影略暗"), visionResult.issues)

        // OpenAI response with non-primitive finish_reason and reasoning_content
        val malformedOpenAi = """
            {
              "choices": [
                {
                  "finish_reason": {"code": "stop"},
                  "message": {
                    "content": [{"text": "正常段落"}, {"text": {"bad": 1}}],
                    "reasoning_content": ["not_a_string"],
                    "tool_calls": [
                      {
                        "id": {"bad": "id"},
                        "function": {
                          "name": "tool_x",
                          "arguments": {"k": "v"}
                        }
                      }
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val turn = client.parseTurnResult(AgentProviderKind.OPENAI_COMPATIBLE, malformedOpenAi)
        assertEquals("正常段落", turn.content)
        assertEquals("", turn.reasoningContent)
        assertEquals("", turn.finishReason)
        assertEquals(1, turn.toolCalls.size)
        assertEquals("tool_x", turn.toolCalls[0].name)
        assertEquals("""{"k":"v"}""", turn.toolCalls[0].argumentsJson)

        // Invalid root type must throw IOException rather than IllegalArgumentException
        try {
            client.parseTurnResult(AgentProviderKind.ANTHROPIC, """["unexpected_root_array"]""")
            fail("Expected IOException for non-object Anthropic root")
        } catch (_: IOException) {
            // expected
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun oversizedLocalImage_isRejectedSafelyWithoutOomOrHttpCall() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val oversizedFile = File(tempFolder.root, "huge_image.png")
            RandomAccessFile(oversizedFile, "rw").use { raf ->
                raf.setLength(NovelAgentClient.VISION_RAW_FALLBACK_MAX_BYTES + 1024L * 1024L)
            }

            val client = NovelAgentClient(maxRetries = 0)

            // Use Android's decoder: the legacy Robolectric shadow invents a bitmap for zero-filled files.
            try {
                client.encodeLocalImageSafely(oversizedFile)
                fail("Expected IOException for oversized image > 4MB")
            } catch (e: IOException) {
                assertTrue(e.message.orEmpty().contains("4MB"))
            }

            // inspectImage must return structured failure without firing an HTTP request
            val profile = AgentModelProfile(
                id = "p_vision",
                name = "Vision",
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = server.url("").toString().trimEnd('/'),
                modelName = "gemini-2.5-flash",
                apiKeyAlias = "k"
            )
            val result = client.inspectImage(
                profile = profile,
                apiKey = "test-key",
                imagePath = oversizedFile.absolutePath,
                expectedDescription = "雪夜孤城剧照"
            )

            assertFalse(result.passed)
            assertTrue(result.reviewError)
            assertEquals(0, result.score)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun visionInspection_supportsAnthropicAndGeminiPayloads() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val smallImage = File(tempFolder.root, "frame.png")
            com.huangguo.drama.comic.writeComicTestPng(smallImage)
            smallImage.appendText("not-image-metadata")

            // 1. Anthropic Vision
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "stop_reason": "end_turn",
                          "content": [
                            {"type": "text", "text": "{\"passed\": true, \"score\": 92, \"summary\": \"画面质感优秀\", \"issues\": []}"}
                          ]
                        }
                        """.trimIndent()
                    )
            )
            // 2. Gemini Vision
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "candidates": [
                            {
                              "finishReason": "STOP",
                              "content": {
                                "role": "model",
                                "parts": [
                                  {"text": "{\"passed\": false, \"score\": 55, \"summary\": \"服装颜色不符\", \"issues\": [\"主角应穿黑衣\"]}"}
                                ]
                              }
                            }
                          ]
                        }
                        """.trimIndent()
                    )
            )

            val client = NovelAgentClient(maxRetries = 0)

            val anthropicProfile = AgentModelProfile(
                id = "v_ant",
                name = "Claude Vision",
                providerKind = AgentProviderKind.ANTHROPIC,
                baseUrl = server.url("/v1").toString(),
                modelName = "claude-sonnet-4-20250514",
                apiKeyAlias = "k"
            )
            val antResult = client.inspectImage(anthropicProfile, "sk-ant", smallImage.absolutePath, "雪夜黑衣剑客")
            assertTrue(antResult.passed)
            assertEquals(92, antResult.score)

            val antReq = server.takeRequest(5, TimeUnit.SECONDS)
            val antJson = json.parseToJsonElement(antReq?.body?.readUtf8().orEmpty()) as JsonObject
            val antContent = ((antJson["messages"] as JsonArray)[0] as JsonObject)["content"] as JsonArray
            val antImageBlock = antContent[1] as JsonObject
            assertEquals("image", (antImageBlock["type"] as? JsonPrimitive)?.contentOrNull)
            assertEquals(
                "base64",
                ((antImageBlock["source"] as JsonObject)["type"] as? JsonPrimitive)?.contentOrNull
            )

            val geminiProfile = AgentModelProfile(
                id = "v_gem",
                name = "Gemini Vision",
                providerKind = AgentProviderKind.GEMINI,
                baseUrl = server.url("").toString().trimEnd('/'),
                modelName = "gemini-2.5-flash",
                apiKeyAlias = "k"
            )
            val gemResult = client.inspectImage(geminiProfile, "AIza-key", smallImage.absolutePath, "雪夜黑衣剑客")
            assertFalse(gemResult.passed)
            assertEquals(55, gemResult.score)
            assertEquals(listOf("主角应穿黑衣"), gemResult.issues)

            val gemReq = server.takeRequest(5, TimeUnit.SECONDS)
            val gemJson = json.parseToJsonElement(gemReq?.body?.readUtf8().orEmpty()) as JsonObject
            val gemParts = ((gemJson["contents"] as JsonArray)[0] as JsonObject)["parts"] as JsonArray
            val inlineData = (gemParts[1] as JsonObject)["inlineData"] as JsonObject
            assertEquals("image/png", (inlineData["mimeType"] as? JsonPrimitive)?.contentOrNull)
            val sent = java.util.Base64.getDecoder().decode((inlineData.getValue("data") as JsonPrimitive).content)
            assertFalse(String(sent, Charsets.ISO_8859_1).contains("not-image-metadata"))
            smallImage.writeText("not an image")
            assertTrue(client.inspectImage(geminiProfile, "unused", smallImage.absolutePath, "雪夜").reviewError)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun visionInspection_honorsOptInThinkingAndExplicitOrUnsetLimits() = runBlocking {
        val image = File(tempFolder.root, "review.png")
        com.huangguo.drama.comic.writeComicTestPng(image)
        val client = NovelAgentClient(maxRetries = 0)
        val verdict = JsonPrimitive("""{"passed":true,"score":95,"summary":"ok","issues":[]}""")
        val server = MockWebServer()
        server.start()
        try {
            val models = listOf(
                AgentProviderKind.OPENAI_COMPATIBLE to "antigravity-bridge/gemini-4-hydrogen",
                AgentProviderKind.OPENAI_COMPATIBLE to "gpt-5",
                AgentProviderKind.ANTHROPIC to "claude-sonnet-4-5",
                AgentProviderKind.GEMINI to "gemini-2.5-flash"
            )
            for ((kind, model) in models) {
                val reply = when (kind) {
                    AgentProviderKind.ANTHROPIC -> """{"stop_reason":"end_turn","content":[{"type":"text","text":$verdict}]}"""
                    AgentProviderKind.GEMINI -> """{"candidates":[{"finishReason":"STOP","content":{"parts":[{"text":$verdict}]}}]}"""
                    else -> """{"choices":[{"finish_reason":"stop","message":{"content":$verdict}}]}"""
                }
                for ((limit, enabled) in listOf(128 to false, 0 to true, 1_000_000 to true)) {
                    val profile = AgentModelProfile(
                        "review", "Vision", kind, server.url("/").toString(), model, "k",
                        maxTokens = limit, thinkingEnabled = enabled, thinkingEffort = AgentThinkingEffort.HIGH
                    )
                    server.enqueue(MockResponse().setBody(reply))
                    assertTrue(client.inspectImage(profile, "test-key", image.absolutePath, "画面质检").passed)
                    val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                    val payload = json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val chat = client.buildChatPayload(profile.copy(temperature = 0.1), emptyList(), emptyList())
                    val contentKey = if (kind == AgentProviderKind.GEMINI) "contents" else "messages"
                    assertEquals("$model limit=$limit", chat - contentKey, payload - contentKey)
                    val options = payload["generationConfig"]?.jsonObject ?: payload
                    val tokenField = when {
                        kind == AgentProviderKind.GEMINI -> "maxOutputTokens"
                        model == "gpt-5" -> "max_completion_tokens"
                        else -> "max_tokens"
                    }
                    val expected = when {
                        limit > 0 -> limit
                        kind == AgentProviderKind.ANTHROPIC -> profile.thinkingEffort.budgetTokens + 4096
                        else -> null
                    }
                    assertEquals(expected, options.int(tokenField))
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancellation_abortsInFlightHttpRequestPromptly() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setHeadersDelay(5, TimeUnit.SECONDS)
                    .setResponseCode(200)
                    .setBody("""{"choices":[{"message":{"content":"late"}}]}""")
            )

            val client = NovelAgentClient(
                httpClient = OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build(),
                maxRetries = 0
            )
            val profile = AgentModelProfile(
                id = "p_cancel",
                name = "CancelTest",
                providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
                baseUrl = server.url("/v1").toString(),
                modelName = "gpt-4o",
                apiKeyAlias = "k",
                timeoutSec = 15
            )

            val startMs = System.currentTimeMillis()
            val deferred = async {
                client.completeWithTools(
                    profile = profile,
                    apiKey = "sk-test",
                    messages = listOf(AgentLlmMessage(role = "user", content = "hello")),
                    tools = emptyList()
                )
            }
            delay(150L)
            deferred.cancel()
            try {
                deferred.await()
                fail("Expected CancellationException")
            } catch (_: CancellationException) {
                // expected
            }
            val elapsedMs = System.currentTimeMillis() - startMs
            assertTrue("Cancellation should abort promptly, took ${elapsedMs}ms", elapsedMs < 2_500L)
        } finally {
            server.shutdown()
        }
    }
}
