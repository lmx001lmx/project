package com.huangguo.drama.agent

import com.huangguo.drama.data.local.SecretCipher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class NovelAgentCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSecretCipher : SecretCipher {
        override fun encrypt(plainText: String): String {
            val encoded = Base64.getEncoder().encodeToString(plainText.toByteArray(Charsets.UTF_8))
            return "ENC_TEST:$encoded"
        }

        override fun decrypt(cipherText: String): String {
            require(cipherText.startsWith("ENC_TEST:")) { "Corrupted ciphertext" }
            val payload = cipherText.removePrefix("ENC_TEST:")
            return String(Base64.getDecoder().decode(payload), Charsets.UTF_8)
        }
    }

    private class ScriptedLlmBackend(
        private val turns: ArrayDeque<AgentLlmTurnResult>
    ) : AgentLlmBackend {
        val recordedMessages = mutableListOf<List<AgentLlmMessage>>()

        override suspend fun completeWithTools(
            profile: AgentModelProfile,
            apiKey: String,
            messages: List<AgentLlmMessage>,
            tools: List<AgentToolSpec>
        ): AgentLlmTurnResult {
            recordedMessages.add(messages)
            return if (turns.isNotEmpty()) {
                turns.removeFirst()
            } else {
                AgentLlmTurnResult(content = "所有任务已完成。")
            }
        }

        override suspend fun inspectImageWithVision(
            profile: AgentModelProfile,
            apiKey: String,
            imageFile: File,
            expectedDescription: String
        ): VisionInspectionResult = VisionInspectionResult(
            passed = true,
            score = 92,
            summary = "符合 16:9 电影级写实风格与角色描述"
        )
    }

    private class FakeNovelToolExecutor(
        private val videoEstimatedCostCny: Double = 40.0
    ) : NovelToolExecutor {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val executedTools = mutableListOf<Pair<String, String>>()

        override fun toolSpecs(): List<AgentToolSpec> = RepositoryNovelToolExecutor.DEFAULT_TOOL_SPECS

        override suspend fun execute(
            toolName: String,
            argsJson: String,
            context: ToolExecutionContext
        ): AgentToolExecutionResult {
            executedTools.add(toolName to argsJson)
            val args = runCatching { json.parseToJsonElement(argsJson).jsonObject }.getOrNull()

            return when (toolName) {
                "import_novel_text" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "已导入《雪夜孤城》第 1 章",
                    payloadJson = buildJsonObject {
                        put("project_id", "proj_snow_city")
                        put("project_title", "雪夜孤城")
                        put("chapter_count", 1)
                    }.toString()
                )
                "build_story_bible" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "故事圣经构建完成：2 名角色、2 个场景",
                    payloadJson = buildJsonObject {
                        put("project_id", context.projectId)
                        put("total_characters", 2)
                        put("total_scenes", 2)
                    }.toString()
                )
                "generate_character_portraits" -> {
                    val hasCoreGrant = context.approvedPortraitProjectId != null &&
                        (context.approvedPortraitProjectId == context.projectId || context.approvedPortraitProjectId == "*")
                    if (hasCoreGrant) {
                        context.onConsumePortraitApproval()
                    }
                    val feedback = args?.get("appearance_feedback")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val portraitPath = if (feedback.isNotEmpty()) {
                        "/tmp/portraits/hero_v2.png"
                    } else {
                        "/tmp/portraits/hero_v1.png"
                    }
                    val approval = if (context.approvalPolicy.pauseAfterCharacterPortraits && !hasCoreGrant) {
                        AgentApprovalRequest(
                            id = "appr_portrait_${executedTools.size}",
                            kind = ApprovalKind.CHARACTER_PORTRAITS,
                            title = "请确认角色定妆照",
                            description = "请审阅角色定妆照是否符合原著气质",
                            previewPaths = listOf(portraitPath),
                            metadataJson = buildJsonObject {
                                put("project_id", context.projectId.ifBlank { "proj_snow_city" })
                            }.toString()
                        )
                    } else {
                        null
                    }
                    AgentToolExecutionResult(
                        ok = true,
                        summary = if (feedback.isNotEmpty()) {
                            "已按意见「$feedback」重绘角色定妆照"
                        } else {
                            "角色定妆照已生成，等待确认"
                        },
                        payloadJson = buildJsonObject {
                            put("portrait_path", portraitPath)
                            put("awaiting_approval", approval != null)
                        }.toString(),
                        artifactPaths = listOf(portraitPath),
                        approvalRequest = approval
                    )
                }
                "adapt_chapter_storyboard" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "第 1 章已忠实改编为 8 个分镜",
                    payloadJson = buildJsonObject {
                        put("episode_id", "ep_1")
                        put("shot_count", 8)
                    }.toString()
                )
                "check_and_repair_fidelity" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "第 1 章原著忠实度 98%，无遗漏对白",
                    payloadJson = buildJsonObject {
                        put("after_overall_fidelity_percent", 98)
                    }.toString()
                )
                "generate_chapter_keyframes" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "第 1 章 8 个分镜首帧已生成",
                    payloadJson = buildJsonObject {
                        put("keyframes_ready", 8)
                    }.toString(),
                    artifactPaths = listOf("/tmp/kf/shot_1.png")
                )
                "generate_chapter_videos" -> {
                    val episodeId = "ep_1"
                    val hasBudgetGrant = context.consumeBudgetApproval(episodeId, toolName, videoEstimatedCostCny)
                    val cap = context.approvalPolicy.budgetCapCny
                    val shouldBlock = !hasBudgetGrant &&
                        RepositoryNovelToolExecutor.shouldTriggerBudgetGate(
                            policy = context.approvalPolicy,
                            realSpentCny = context.spentCny,
                            estimatedCostCny = videoEstimatedCostCny
                        )
                    if (shouldBlock) {
                        val approval = AgentApprovalRequest(
                            id = "appr_budget_${executedTools.size}",
                            kind = ApprovalKind.BUDGET_LIMIT,
                            title = "视频渲染预计超出预算上限",
                            description = "预计花费 ¥$videoEstimatedCostCny，超过上限 ¥$cap",
                            estimatedCostCny = videoEstimatedCostCny,
                            currentSpentCny = context.spentCny,
                            budgetCapCny = cap,
                            metadataJson = buildJsonObject {
                                put("project_id", context.projectId.ifBlank { "proj_snow_city" })
                                put("episode_id", episodeId)
                                put("tool_name", RepositoryNovelToolExecutor.TOOL_GENERATE_CHAPTER_VIDEOS)
                                put("estimated_cost_cny", videoEstimatedCostCny)
                            }.toString()
                        )
                        AgentToolExecutionResult(
                            ok = true,
                            summary = "触发预算审批拦截",
                            payloadJson = buildJsonObject {
                                put("paused_for_budget", true)
                                put("estimated_cost_cny", videoEstimatedCostCny)
                            }.toString(),
                            approvalRequest = approval
                        )
                    } else {
                        AgentToolExecutionResult(
                            ok = true,
                            summary = "第 1 章 8 个视频镜头渲染完成",
                            payloadJson = buildJsonObject {
                                put("completed_shots", 8)
                                put("cost_delta_cny", videoEstimatedCostCny)
                            }.toString(),
                            previewVideoPath = "/tmp/shots/shot_1.mp4",
                            costDeltaCny = videoEstimatedCostCny
                        )
                    }
                }
                "generate_chapter_voiceover" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "第 1 章角色配音合成完成",
                    payloadJson = buildJsonObject {
                        put("generated_audio_count", 8)
                    }.toString()
                )
                "compose_chapter_video" -> AgentToolExecutionResult(
                    ok = true,
                    summary = "第 1 章完整电影 MP4 已合成",
                    payloadJson = buildJsonObject {
                        put("output_mp4_path", "/tmp/exports/chapter_01_cinema.mp4")
                    }.toString(),
                    artifactPaths = listOf("/tmp/exports/chapter_01_cinema.mp4"),
                    previewVideoPath = "/tmp/exports/chapter_01_cinema.mp4"
                )
                else -> AgentToolExecutionResult(
                    ok = false,
                    summary = "未知工具: $toolName",
                    payloadJson = """{"error":"unknown_tool"}"""
                )
            }
        }
    }

    private suspend fun setupSlotStoreWithDirectorKey(filesDir: File): AgentModelSlotStore {
        val store = AgentModelSlotStore(filesDir = filesDir, cipher = FakeSecretCipher())
        val directorProfile = AgentModelProfile(
            id = "director_test",
            name = "Test Director",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelName = "deepseek-chat",
            apiKeyAlias = AgentModelSlotStore.ALIAS_DIRECTOR_KEY
        )
        store.upsertProfile(directorProfile, apiKey = "sk-test-director-secret-123456")
        store.assignSlot(AgentModelSlot.DIRECTOR, directorProfile.id)
        return store
    }

    @Test
    fun duplicateImportsReuseOneWriteButKeepBothProtocolResults() = runTest {
        for (native in listOf(false, true)) {
            val dir = tempFolder.newFolder()
            val calls = listOf(
                AgentLlmToolCall("first", "import_novel_text", """{"novel_text":"原文","title":"雨"}"""),
                AgentLlmToolCall("second", "import_novel_text", """{"title":"雨", "novel_text":"原文"}""")
            )
            val replay = if (!native) null else AgentNativeReplay(AgentProviderKind.GEMINI, calls.map { call ->
                buildJsonObject { put("functionCall", buildJsonObject { put("name", call.name); put("id", call.id) }) }
            })
            val backend = ScriptedLlmBackend(ArrayDeque(listOf(AgentLlmTurnResult("", toolCalls = calls, nativeReplay = replay))))
            val executor = FakeNovelToolExecutor()
            val core = NovelAgentCore(setupSlotStoreWithDirectorKey(dir), AgentSessionStore(dir), backend, executor,
                ioDispatcher = StandardTestDispatcher(testScheduler))
            core.sendUserMessage("导入小说")
            assertEquals(1, executor.executedTools.size)
            val results = backend.recordedMessages.last().filter { it.role == "tool" }
            assertEquals(calls.map { it.id }, results.map { it.toolCallId })
            assertEquals(results.first().content, results.last().content)
            assertEquals("proj_snow_city", core.sessionState.value.projectId)
        }
    }

    @Test
    fun latestSourceAndSkillSurviveLargeSignedHistoryWithoutOrphanedResults() = runTest {
        val dir = tempFolder.newFolder()
        val core = NovelAgentCore(setupSlotStoreWithDirectorKey(dir), AgentSessionStore(dir), ScriptedLlmBackend(ArrayDeque()),
            FakeNovelToolExecutor(), contextCompactor = { messages, title -> AgentContextCompactor.compact(messages, title).messages })
        val old = List(4) { n ->
            AgentChatMessage("old$n", AgentMessageRole.ASSISTANT, "", nativeReplay = AgentNativeReplay(AgentProviderKind.GEMINI,
                listOf(buildJsonObject { put("thoughtSignature", "z".repeat(20_000)) })), toolInvocations = listOf(
                AgentToolInvocation("id$n", "history", "历史", payloadJson = "{}")))
        }
        val tools = listOf("source" to 3_000, "skill" to 5_000).map { (name, size) ->
            val text = "开头" + "文".repeat(size / 2) + "中间" + "本".repeat(size / 2) + "结尾"
            AgentToolInvocation(name, name, name, payloadJson = buildJsonObject { put(name, text) }.toString())
        }
        val history = old + AgentChatMessage("current", AgentMessageRole.ASSISTANT, "", toolInvocations = tools)
        val request = core.buildLlmConversation(AgentSessionState("long", messages = history))
        assertEquals(tools.map { it.payloadJson }, request.takeLast(2).map { it.content })
        assertEquals(request.flatMap { it.toolCalls }.map { it.id }, request.filter { it.role == "tool" }.map { it.toolCallId })
        assertTrue(request.count { it.nativeReplay != null } < old.size)
        assertTrue(request.filter { it.nativeReplay != null }.all { it.toolCalls.size == 1 })
    }

    @Test
    fun truncatedDirectorTurnCannotDispatchItsPartialTool() = runTest {
        val dir = tempFolder.newFolder()
        val executor = FakeNovelToolExecutor()
        val call = AgentLlmToolCall("i", "import_novel_text", "{}")
        val backend = ScriptedLlmBackend(ArrayDeque(listOf(AgentLlmTurnResult("半句", toolCalls = listOf(call), finishReason = "MAX_TOKENS"))))
        val core = NovelAgentCore(setupSlotStoreWithDirectorKey(dir), AgentSessionStore(dir), backend, executor,
            ioDispatcher = StandardTestDispatcher(testScheduler))
        core.sendUserMessage("导入")
        assertTrue(executor.executedTools.isEmpty())
        assertEquals(1, backend.recordedMessages.size)
        assertTrue(core.sessionState.value.messages.last().content.contains("截断"))
        assertNotNull(AgentLlmTurnResult("", finishReason = "end_turn").incompleteReason())
        assertNotNull(AgentLlmTurnResult("半句", finishReason = "content_filter").incompleteReason())
        assertNull(AgentLlmTurnResult("完成", finishReason = "STOP").incompleteReason())
    }

    @Test
    fun signedComicCallsExecuteOnceAndKeepBothResultsWithoutBindingDefaultProject() = runTest {
        val files = tempFolder.newFolder("signed-comic")
        val tool = NovelAgentComicTools.TOOL_REGENERATE_COMIC_PANEL
        val calls = listOf(AgentLlmToolCall("a", tool, """{"chapter_id":"c","panel_index":4}"""),
            AgentLlmToolCall("b", tool, """{"panel_index":4, "chapter_id":"c"}"""))
        val replay = AgentNativeReplay(AgentProviderKind.GEMINI, calls.map { call -> buildJsonObject {
            put("thoughtSignature", "opaque-${call.id}")
            put("functionCall", buildJsonObject { put("id", call.id); put("name", tool) })
        } })
        val llm = ScriptedLlmBackend(ArrayDeque(listOf(AgentLlmTurnResult("", toolCalls = calls, nativeReplay = replay))))
        val executor = object : NovelToolExecutor {
            var count = 0
            override fun toolSpecs() = NovelAgentComicTools.toolSpecs()
            override suspend fun execute(toolName: String, argsJson: String, context: ToolExecutionContext): AgentToolExecutionResult {
                count++
                return AgentToolExecutionResult(true, "已完成", """{"project_id":"default_comic_project"}""", costDeltaCny = 0.15)
            }
        }
        val core = NovelAgentCore(setupSlotStoreWithDirectorKey(files), AgentSessionStore(files), llm, executor,
            ioDispatcher = StandardTestDispatcher(testScheduler), contextCompactor = { messages, _ -> messages.take(1) })
        core.sendUserMessage("重绘第 4 格")
        assertEquals(1, executor.count)
        assertEquals("", core.sessionState.value.projectId)
        assertEquals(0.15, core.sessionState.value.spentCny, 1e-6)
        val history = llm.recordedMessages.last()
        assertEquals(replay, history.single { it.role == "assistant" }.nativeReplay)
        assertEquals(listOf("a", "b"), history.filter { it.role == "tool" }.map { it.toolCallId })
    }

    @Test
    fun comicApprovalResumesOriginalInvocationBeforeNextDirectorTurn() = runTest {
        val files = tempFolder.newFolder("comic-approval")
        val call = AgentLlmToolCall("request", NovelAgentComicTools.TOOL_DELETE_COMIC_CHAPTER, """{"chapter_id":"exact"}""")
        val llm = ScriptedLlmBackend(ArrayDeque(listOf(AgentLlmTurnResult("", toolCalls = listOf(call)))))
        val executor = object : NovelToolExecutor {
            var deletes = 0
            override fun toolSpecs() = NovelAgentComicTools.toolSpecs()
            override suspend fun execute(toolName: String, argsJson: String, context: ToolExecutionContext): AgentToolExecutionResult {
                assertEquals(1, llm.recordedMessages.size)
                assertEquals(call.argumentsJson, argsJson)
                if (!context.consumeComicApproval("exact-v1")) return AgentToolExecutionResult(true, "等待", "{}",
                    approvalRequest = AgentApprovalRequest("approval", ApprovalKind.COMIC_MUTATION, "删除", "第 1 话",
                        metadataJson = """{"comic_scope":"exact-v1"}"""))
                assertFalse(context.consumeComicApproval("exact-v1"))
                deletes++
                return AgentToolExecutionResult(true, "已删除", """{"deleted":true}""")
            }
        }
        val core = NovelAgentCore(setupSlotStoreWithDirectorKey(files), AgentSessionStore(files), llm, executor,
            ioDispatcher = StandardTestDispatcher(testScheduler))
        core.sendUserMessage("删除这一话")
        assertEquals(0, executor.deletes)
        core.respondToApproval("approval", true)
        core.respondToApproval("approval", true)
        assertEquals(1, executor.deletes)
        assertNull(core.sessionState.value.pendingApproval)
        assertEquals(ToolCallStatus.SUCCEEDED, core.sessionState.value.messages.flatMap { it.toolInvocations }.single().status)
    }

    @Test
    fun toolSchemas_neverExposeBypassParams_andExposeRevisionFeedback() {
        val specs = RepositoryNovelToolExecutor.DEFAULT_TOOL_SPECS
        assertTrue(specs.isNotEmpty())
        specs.forEach { spec ->
            assertFalse(
                "Tool ${spec.name} must NOT expose bypass_approval",
                spec.parametersSchemaJson.contains("bypass_approval")
            )
            assertFalse(
                "Tool ${spec.name} must NOT expose bypass_budget_pause",
                spec.parametersSchemaJson.contains("bypass_budget_pause")
            )
        }
        val storyboardSpec = specs.firstOrNull {
            it.name == RepositoryNovelToolExecutor.TOOL_ADAPT_CHAPTER_STORYBOARD
        }
        assertNotNull(storyboardSpec)
        assertTrue(storyboardSpec!!.parametersSchemaJson.contains("revision_feedback"))
    }

    @Test
    fun coreApprovalToken_unblocksBudgetWithoutBypassArg_andPreventsInfiniteLoop() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("core_approval_token")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        slotStore.saveApprovalPolicy(
            AgentApprovalPolicy(
                pauseAfterCharacterPortraits = true,
                pauseOnBudgetLimit = true,
                pauseAfterChapterStoryboard = false,
                budgetCapCny = 50.0
            )
        )
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor(videoEstimatedCostCny = 120.0)

        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    AgentLlmTurnResult(
                        content = "开始渲染第 1 章视频。",
                        toolCalls = listOf(AgentLlmToolCall("b1", "generate_chapter_videos", """{"chapter_number":1}"""))
                    ),
                    // LLM re-calls generate_chapter_videos WITHOUT any bypass_* parameter; core grant must allow it once!
                    AgentLlmTurnResult(
                        content = "用户已放行预算，重新调用视频渲染。",
                        toolCalls = listOf(AgentLlmToolCall("b2", "generate_chapter_videos", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "第 1 章视频渲染完成！"
                    )
                )
            )
        )

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("渲染第 1 章视频")
        val paused = core.sessionState.value
        assertNotNull(paused.pendingApproval)
        assertEquals(ApprovalKind.BUDGET_LIMIT, paused.pendingApproval?.kind)

        // Approve WITHOUT raising budget cap — one-time core token must unblock the next call cleanly
        core.respondToApproval(requestId = paused.pendingApproval!!.id, approved = true)

        val resumed = core.sessionState.value
        assertNull(resumed.pendingApproval)
        assertFalse(resumed.isRunning)
        assertEquals(120.0, resumed.spentCny, 0.01)
        assertEquals("/tmp/shots/shot_1.mp4", resumed.latestPreviewVideoPath)
        assertEquals(2, executor.executedTools.count { it.first == "generate_chapter_videos" })
    }

    @Test
    fun multiToolCallPause_marksRemainingPendingToolsFailedWithExplicitSkippedPayload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("multi_tool_pause")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor()

        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    // Single assistant turn emits 2 tool calls: first pauses for approval, second must be marked FAILED/skipped
                    AgentLlmTurnResult(
                        content = "先生成定妆照，再改编第一章分镜。",
                        toolCalls = listOf(
                            AgentLlmToolCall("tc_1", "generate_character_portraits", "{}"),
                            AgentLlmToolCall("tc_2", "adapt_chapter_storyboard", """{"chapter_number":1}""")
                        )
                    ),
                    AgentLlmTurnResult(content = "已收到审批结果并完成后续处理。")
                )
            )
        )

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("生成定妆照并改编第一章")

        val paused = core.sessionState.value
        assertFalse(paused.isRunning)
        assertNotNull(paused.pendingApproval)
        assertEquals(listOf("generate_character_portraits"), executor.executedTools.map { it.first })

        val assistantMsg = paused.messages.last { it.role == AgentMessageRole.ASSISTANT }
        assertEquals(2, assistantMsg.toolInvocations.size)
        assertEquals(ToolCallStatus.WAITING_APPROVAL, assistantMsg.toolInvocations[0].status)
        assertEquals(ToolCallStatus.FAILED, assistantMsg.toolInvocations[1].status)
        assertEquals(
            NovelAgentCore.SKIPPED_PAUSED_FOR_APPROVAL_JSON,
            assistantMsg.toolInvocations[1].payloadJson
        )

        // Resume and verify the LLM receives explicit skipped payload, NEVER fake "{}"
        core.respondToApproval(requestId = paused.pendingApproval!!.id, approved = true)
        val secondTurnMessages = llm.recordedMessages.last()
        val skippedToolMsg = secondTurnMessages.firstOrNull { it.role == "tool" && it.toolCallId == "tc_2" }
        assertNotNull(skippedToolMsg)
        assertEquals(NovelAgentCore.SKIPPED_PAUSED_FOR_APPROVAL_JSON, skippedToolMsg?.content)
        assertFalse(skippedToolMsg?.content == "{}")
    }

    @Test
    fun lostResponseDoesNotTriggerAnotherDirectorPost() = runTest {
        val attempts = AtomicInteger(0)
        val http = OkHttpClient.Builder().addInterceptor {
            attempts.incrementAndGet()
            throw java.io.IOException("response lost")
        }.build()
        val profile = AgentModelProfile(id = "lost", name = "Test", providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1", modelName = "test-model", apiKeyAlias = "test")
        val failure = runCatching {
            NovelAgentClient(httpClient = http, maxRetries = 3, baseRetryDelayMs = 1L).completeWithTools(
                profile, "test-key", listOf(AgentLlmMessage("user", "hi")), emptyList()
            )
        }.exceptionOrNull()
        assertTrue(failure is AgentTransportExhaustedException)
        assertEquals(1, attempts.get())
    }

    @Test
    fun http400Error_isNotRetriedAndThrowsNonRetryableHttpException() = runTest {
        val attempts = AtomicInteger(0)
        val mockHttpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                attempts.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(400)
                    .message("Bad Request")
                    .body("""{"error":{"message":"invalid parameter"}}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val client = NovelAgentClient(
            httpClient = mockHttpClient,
            maxRetries = 3,
            baseRetryDelayMs = 10L
        )
        val profile = AgentModelProfile(
            id = "p_400",
            name = "Test",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelName = "test-model",
            apiKeyAlias = "k"
        )

        try {
            client.completeWithTools(
                profile = profile,
                apiKey = "sk-test",
                messages = listOf(AgentLlmMessage(role = "user", content = "hi")),
                tools = emptyList()
            )
            fail("Expected NonRetryableHttpException for HTTP 400")
        } catch (e: NonRetryableHttpException) {
            assertEquals(400, e.statusCode)
            assertEquals(1, attempts.get())
        }
    }

    @Test
    fun budgetLabelMatchesTheApprovalGateForDisabledPerCallAndCumulativePolicies() {
        val policy = AgentApprovalPolicy(budgetCapCny = 0.50)
        val perCall = policy.copy(budgetCapCny = 0.0)
        val disabled = policy.copy(pauseOnBudgetLimit = false)
        fun gated(p: AgentApprovalPolicy, cost: Double) = RepositoryNovelToolExecutor.shouldTriggerBudgetGate(p, 0.40, cost)
        assertEquals("预算审批已关闭", disabled.budgetApprovalLabel())
        assertFalse(gated(disabled, 1.0))
        for (p in listOf(perCall, policy.copy(budgetCapCny = Double.NaN), policy.copy(budgetCapCny = -1.0))) {
            assertEquals("每次付费前审批", p.budgetApprovalLabel())
            assertFalse(gated(p, 0.0))
            assertTrue(gated(p, 0.01))
        }
        assertEquals("项目累计审批阈值 ¥0.50", policy.budgetApprovalLabel())
        assertFalse(gated(policy, 0.10))
        assertTrue(gated(policy, 0.11))
    }

    @Test
    fun zeroBudgetCap_interceptsPaidCallsWhenPauseOnBudgetLimitEnabled() = runTest {
        val zeroCapEnabled = AgentApprovalPolicy(
            pauseAfterCharacterPortraits = false,
            pauseOnBudgetLimit = true,
            pauseAfterChapterStoryboard = false,
            budgetCapCny = 0.0
        )
        assertTrue(
            RepositoryNovelToolExecutor.shouldTriggerBudgetGate(
                policy = zeroCapEnabled,
                realSpentCny = 0.0,
                estimatedCostCny = 0.15
            )
        )
        assertFalse(
            RepositoryNovelToolExecutor.shouldTriggerBudgetGate(
                policy = zeroCapEnabled,
                realSpentCny = 0.0,
                estimatedCostCny = 0.0
            )
        )
        assertFalse(
            RepositoryNovelToolExecutor.shouldTriggerBudgetGate(
                policy = zeroCapEnabled.copy(pauseOnBudgetLimit = false),
                realSpentCny = 0.0,
                estimatedCostCny = 50.0
            )
        )

        // End-to-end check with NovelAgentCore
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("zero_cap_e2e")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        slotStore.saveApprovalPolicy(zeroCapEnabled)
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor(videoEstimatedCostCny = 15.0)
        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    AgentLlmTurnResult(
                        content = "开始渲染视频。",
                        toolCalls = listOf(AgentLlmToolCall("z1", "generate_chapter_videos", """{"chapter_number":1}"""))
                    )
                )
            )
        )
        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )
        core.sendUserMessage("渲染第一章")
        assertNotNull(core.sessionState.value.pendingApproval)
        assertEquals(ApprovalKind.BUDGET_LIMIT, core.sessionState.value.pendingApproval?.kind)
    }

    @Test
    fun fullAutonomousMultiToolLoop_pausesForPortraitApproval_thenResumesToComposeMp4() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("full_loop")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor(videoEstimatedCostCny = 35.0)

        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    AgentLlmTurnResult(
                        content = "开始导入原著小说。",
                        toolCalls = listOf(
                            AgentLlmToolCall("c1", "import_novel_text", """{"title":"雪夜孤城","novel_text":"第一章 雪夜..."}""")
                        )
                    ),
                    AgentLlmTurnResult(
                        content = "提取故事圣经。",
                        toolCalls = listOf(AgentLlmToolCall("c2", "build_story_bible", "{}"))
                    ),
                    AgentLlmTurnResult(
                        content = "生成角色定妆照。",
                        toolCalls = listOf(AgentLlmToolCall("c3", "generate_character_portraits", "{}"))
                    ),
                    // Resumed after user approves character portraits:
                    AgentLlmTurnResult(
                        content = "改编第 1 章分镜。",
                        toolCalls = listOf(AgentLlmToolCall("c4", "adapt_chapter_storyboard", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "核验并修复原著忠实度。",
                        toolCalls = listOf(AgentLlmToolCall("c5", "check_and_repair_fidelity", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "生成关键首帧。",
                        toolCalls = listOf(AgentLlmToolCall("c6", "generate_chapter_keyframes", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "渲染视频镜头。",
                        toolCalls = listOf(AgentLlmToolCall("c7", "generate_chapter_videos", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "合成角色配音。",
                        toolCalls = listOf(AgentLlmToolCall("c8", "generate_chapter_voiceover", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "合成最终章节电影 MP4。",
                        toolCalls = listOf(AgentLlmToolCall("c9", "compose_chapter_video", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "《雪夜孤城》第 1 章 16:9 真人电影成片已制作完成，欢迎预览！"
                    )
                )
            )
        )

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage(
            text = "请帮我把这篇小说做成 16:9 电影",
            attachedNovelTitle = "雪夜孤城",
            attachedNovelText = "第一章 雪夜\n大雪纷飞，他推开木门说道：“今晚谁也别想离开。”"
        )

        val pausedState = core.sessionState.value
        assertFalse(pausedState.isRunning)
        assertEquals("proj_snow_city", pausedState.projectId)
        assertNotNull(pausedState.pendingApproval)
        assertEquals(ApprovalKind.CHARACTER_PORTRAITS, pausedState.pendingApproval?.kind)
        assertEquals(
            listOf("import_novel_text", "build_story_bible", "generate_character_portraits"),
            executor.executedTools.map { it.first }
        )

        val approvalId = pausedState.pendingApproval?.id.orEmpty()
        core.respondToApproval(requestId = approvalId, approved = true)

        val finalState = core.sessionState.value
        assertFalse(finalState.isRunning)
        assertNull(finalState.pendingApproval)
        assertEquals("/tmp/exports/chapter_01_cinema.mp4", finalState.latestPreviewVideoPath)
        assertEquals(35.0, finalState.spentCny, 0.01)
        assertEquals(
            listOf(
                "import_novel_text",
                "build_story_bible",
                "generate_character_portraits",
                "adapt_chapter_storyboard",
                "check_and_repair_fidelity",
                "generate_chapter_keyframes",
                "generate_chapter_videos",
                "generate_chapter_voiceover",
                "compose_chapter_video"
            ),
            executor.executedTools.map { it.first }
        )

        val reloaded = sessionStore.loadSession(finalState.sessionId)
        assertNotNull(reloaded)
        assertEquals(finalState.latestPreviewVideoPath, reloaded?.latestPreviewVideoPath)
        assertEquals(finalState.messages.size, reloaded?.messages?.size)
    }

    @Test
    fun rejectingBudgetDoesNotCallDirectorOrRunToolsEvenWithoutFeedback() = runTest {
        val filesDir = tempFolder.newFolder("budget_reject")
        val slots = setupSlotStoreWithDirectorKey(filesDir)
        val llm = ScriptedLlmBackend(ArrayDeque())
        val executor = FakeNovelToolExecutor()
        val core = NovelAgentCore(
            slots, AgentSessionStore(filesDir), llm, executor, StandardTestDispatcher(testScheduler),
            initialSession = AgentSessionState(
                sessionId = "budget_reject",
                pendingApproval = AgentApprovalRequest("budget", ApprovalKind.BUDGET_LIMIT, "预算不足", "预计超限")
            )
        )
        core.respondToApproval("budget", approved = false)
        assertTrue(llm.recordedMessages.isEmpty())
        assertTrue(executor.executedTools.isEmpty())
        assertFalse(core.sessionState.value.isRunning)
        assertNull(core.sessionState.value.pendingApproval)
    }

    @Test
    fun budgetCapPause_andResumeAfterUpdatePolicyAndRespondApproval() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("budget_pause")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        slotStore.saveApprovalPolicy(
            AgentApprovalPolicy(
                pauseAfterCharacterPortraits = true,
                pauseOnBudgetLimit = true,
                pauseAfterChapterStoryboard = false,
                budgetCapCny = 50.0
            )
        )
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor(videoEstimatedCostCny = 120.0)

        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    AgentLlmTurnResult(
                        content = "开始渲染第 1 章视频。",
                        toolCalls = listOf(AgentLlmToolCall("b1", "generate_chapter_videos", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "预算已提高并获批，继续渲染视频。",
                        toolCalls = listOf(AgentLlmToolCall("b2", "generate_chapter_videos", """{"chapter_number":1}"""))
                    ),
                    AgentLlmTurnResult(
                        content = "第 1 章视频已全部渲染完成！"
                    )
                )
            )
        )

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("开始渲染第 1 章视频")

        val paused = core.sessionState.value
        assertNotNull(paused.pendingApproval)
        assertEquals(ApprovalKind.BUDGET_LIMIT, paused.pendingApproval?.kind)
        assertEquals(120.0, paused.pendingApproval?.estimatedCostCny ?: 0.0, 0.01)
        assertEquals(50.0, paused.pendingApproval?.budgetCapCny ?: 0.0, 0.01)

        // Atomically raise budget cap and approve
        core.updatePolicyAndRespondApproval(
            newPolicy = paused.approvalPolicy.copy(budgetCapCny = 300.0),
            approvalId = paused.pendingApproval?.id.orEmpty(),
            approved = true
        )

        val resumed = core.sessionState.value
        assertNull(resumed.pendingApproval)
        assertFalse(resumed.isRunning)
        assertEquals(300.0, resumed.approvalPolicy.budgetCapCny, 0.01)
        assertEquals(120.0, resumed.spentCny, 0.01)
        assertEquals("/tmp/shots/shot_1.mp4", resumed.latestPreviewVideoPath)
    }

    @Test
    fun portraitRejectionWithFeedback_triggersRegeneration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("portrait_reject")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor()

        val llm = ScriptedLlmBackend(
            ArrayDeque(
                listOf(
                    AgentLlmTurnResult(
                        content = "先生成第一版角色定妆照。",
                        toolCalls = listOf(AgentLlmToolCall("p1", "generate_character_portraits", "{}"))
                    ),
                    AgentLlmTurnResult(
                        content = "收到反馈，正在按要求调整主角发型并重绘定妆照。",
                        toolCalls = listOf(
                            AgentLlmToolCall(
                                "p2",
                                "generate_character_portraits",
                                """{"appearance_feedback":"把主角改成黑色长发与玄色风衣"}"""
                            )
                        )
                    ),
                    AgentLlmTurnResult(
                        content = "新版角色定妆照已确认通过，准备进入分镜改编。"
                    )
                )
            )
        )

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("生成角色定妆照")

        val firstPause = core.sessionState.value.pendingApproval
        assertNotNull(firstPause)
        assertEquals(ApprovalKind.CHARACTER_PORTRAITS, firstPause?.kind)
        assertEquals(listOf("/tmp/portraits/hero_v1.png"), firstPause?.previewPaths)

        core.respondToApproval(
            requestId = firstPause?.id.orEmpty(),
            approved = false,
            userFeedback = "把主角改成黑色长发与玄色风衣"
        )

        val secondPause = core.sessionState.value.pendingApproval
        assertNotNull(secondPause)
        assertEquals(ApprovalKind.CHARACTER_PORTRAITS, secondPause?.kind)
        assertEquals(listOf("/tmp/portraits/hero_v2.png"), secondPause?.previewPaths)
        assertEquals(2, executor.executedTools.count { it.first == "generate_character_portraits" })

        core.respondToApproval(requestId = secondPause?.id.orEmpty(), approved = true)
        assertNull(core.sessionState.value.pendingApproval)
        assertTrue(core.sessionState.value.messages.last().content.contains("已确认通过"))
    }

    @Test
    fun missingDirectorApiKey_returnsGracefulGuidanceWithoutCrash() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("missing_key")
        val slotStore = AgentModelSlotStore(filesDir = filesDir, cipher = FakeSecretCipher())
        val sessionStore = AgentSessionStore(filesDir)
        val executor = FakeNovelToolExecutor()
        val llm = ScriptedLlmBackend(ArrayDeque())

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("帮我做第一集")

        val state = core.sessionState.value
        assertFalse(state.isRunning)
        assertTrue(executor.executedTools.isEmpty())
        assertTrue(llm.recordedMessages.isEmpty())
        assertTrue(state.messages.last().content.contains("模型设置"))
    }

    @Test
    fun modelSlotStore_roundTripContractAndCorruptionQuarantine() = runTest {
        val filesDir = tempFolder.newFolder("slot_store_rt")
        val cipher = FakeSecretCipher()
        val store = AgentModelSlotStore(filesDir = filesDir, cipher = cipher)

        val defaultPolicy = store.loadApprovalPolicy()
        assertTrue(defaultPolicy.pauseAfterCharacterPortraits)
        assertTrue(defaultPolicy.pauseOnBudgetLimit)
        assertFalse(defaultPolicy.pauseAfterChapterStoryboard)
        assertEquals(200.0, defaultPolicy.budgetCapCny, 0.001)

        val secretKey = "sk-super-secret-value-99887766"
        val profile = AgentModelProfile(
            id = "prof_deepseek",
            name = "DeepSeek Director",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.deepseek.com/v1",
            modelName = "deepseek-chat",
            apiKeyAlias = "alias_deepseek_main"
        )
        assertFalse(store.isProfileConfigured(profile))
        store.upsertProfile(profile, apiKey = secretKey)
        store.assignSlot(AgentModelSlot.DIRECTOR, profile.id)
        store.saveApprovalPolicy(defaultPolicy.copy(budgetCapCny = 350.0))

        assertTrue(store.hasApiKey("alias_deepseek_main"))
        assertTrue("alias_deepseek_main" in store.configuredKeyAliasesState.value)
        assertTrue(store.isProfileConfigured(profile))

        val rawRegistryJson = File(filesDir, AgentModelSlotStore.REGISTRY_FILE_NAME).readText(Charsets.UTF_8)
        assertFalse("Plaintext API key leaked into JSON!", rawRegistryJson.contains(secretKey))

        // Clear key via Track B contract
        store.clearApiKey("alias_deepseek_main")
        assertFalse(store.hasApiKey("alias_deepseek_main"))
        assertFalse(store.isProfileConfigured(profile))

        // Restore key & verify reload
        store.saveApiKey("alias_deepseek_main", secretKey)
        val reloadedStore = AgentModelSlotStore(filesDir = filesDir, cipher = cipher)
        val reloadedProfile = reloadedStore.resolveProfile(AgentModelSlot.DIRECTOR)
        assertNotNull(reloadedProfile)
        assertEquals("deepseek-chat", reloadedProfile?.modelName)
        assertEquals(secretKey, reloadedStore.getApiKey("alias_deepseek_main"))
        assertEquals(350.0, reloadedStore.loadApprovalPolicy().budgetCapCny, 0.001)

        // Corrupt secrets file and verify quarantine + refusal to silently overwrite
        val secretsFile = File(filesDir, AgentModelSlotStore.SECRETS_FILE_NAME)
        secretsFile.writeText("INVALID_CORRUPTED_CIPHERTEXT", Charsets.UTF_8)
        val corruptedStore = AgentModelSlotStore(filesDir = filesDir, cipher = cipher)
        assertTrue(corruptedStore.secretsCorrupted)
        assertTrue(filesDir.listFiles().orEmpty().any { it.name.startsWith("${AgentModelSlotStore.SECRETS_FILE_NAME}.corrupted.") })
        try {
            corruptedStore.saveApiKey("another_alias", "sk-new")
            fail("Expected IllegalStateException when saving over corrupted secrets store")
        } catch (_: IllegalStateException) {
            // expected
        }
        corruptedStore.resetCorruptedSecrets()
        assertFalse(corruptedStore.secretsCorrupted)
        corruptedStore.saveApiKey("another_alias", "sk-new")
        assertEquals("sk-new", corruptedStore.getApiKey("another_alias"))
    }

    @Test
    fun sessionStore_roundTripListLoadDelete() = runTest {
        val filesDir = tempFolder.newFolder("session_store_rt")
        val store = AgentSessionStore(filesDir)

        val s1 = AgentSessionState(
            sessionId = "sess_alpha",
            projectId = "proj_1",
            projectTitle = "大奉打更人",
            messages = listOf(
                AgentChatMessage(id = "m1", role = AgentMessageRole.USER, content = "开始改编第一章")
            ),
            spentCny = 12.5,
            updatedAtMs = 1_000L
        )
        val s2 = AgentSessionState(
            sessionId = "sess_beta",
            projectId = "proj_2",
            projectTitle = "诡秘之主",
            messages = listOf(
                AgentChatMessage(id = "m2", role = AgentMessageRole.USER, content = "导入卷一")
            ),
            spentCny = 25.0,
            updatedAtMs = 2_000L
        )

        store.saveSession(s1)
        store.saveSession(s2)

        val list = store.listSessions()
        assertEquals(2, list.size)
        assertEquals("sess_beta", list[0].sessionId)
        assertEquals("sess_alpha", list[1].sessionId)

        val loaded = store.loadSession("sess_alpha")
        assertNotNull(loaded)
        assertEquals("大奉打更人", loaded?.projectTitle)
        assertEquals(12.5, loaded?.spentCny ?: 0.0, 0.001)

        val byProject = store.findLatestSessionForProject("proj_2")
        assertNotNull(byProject)
        assertEquals("sess_beta", byProject?.sessionId)

        assertTrue(store.deleteSession("sess_alpha"))
        assertNull(store.loadSession("sess_alpha"))
        assertEquals(1, store.listSessions().size)
    }
}
