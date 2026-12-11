package com.huangguo.drama.agent

import com.huangguo.drama.data.local.SecretCipher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class NovelAgentCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeSecretCipher : SecretCipher {
        override fun encrypt(plainText: String): String {
            val encoded = Base64.getEncoder().encodeToString(plainText.toByteArray(Charsets.UTF_8))
            return "ENC_TEST:$encoded"
        }

        override fun decrypt(cipherText: String): String {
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

        override fun toolSpecs(): List<AgentToolSpec> = listOf(
            spec("import_novel_text", "导入小说正文"),
            spec("build_story_bible", "构建故事圣经"),
            spec("generate_character_portraits", "生成角色定妆照"),
            spec("adapt_chapter_storyboard", "原著忠实改编分镜"),
            spec("check_and_repair_fidelity", "原著忠实度核验与修复"),
            spec("generate_chapter_keyframes", "生成章节分镜首帧"),
            spec("generate_chapter_videos", "生成章节视频镜头"),
            spec("generate_chapter_voiceover", "生成章节配音"),
            spec("compose_chapter_video", "合成章节电影 MP4")
        )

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
                    val bypass = args?.get("bypass_approval")?.jsonPrimitive?.booleanOrNull ?: false
                    val feedback = args?.get("appearance_feedback")?.jsonPrimitive?.contentOrNull.orEmpty()
                    val portraitPath = if (feedback.isNotEmpty()) {
                        "/tmp/portraits/hero_v2.png"
                    } else {
                        "/tmp/portraits/hero_v1.png"
                    }
                    val approval = if (context.approvalPolicy.pauseAfterCharacterPortraits && !bypass) {
                        AgentApprovalRequest(
                            id = "appr_portrait_${executedTools.size}",
                            kind = ApprovalKind.CHARACTER_PORTRAITS,
                            title = "请确认角色定妆照",
                            description = "请审阅角色定妆照是否符合原著气质",
                            previewPaths = listOf(portraitPath)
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
                    val bypass = args?.get("bypass_budget_pause")?.jsonPrimitive?.booleanOrNull ?: false
                    val cap = context.approvalPolicy.budgetCapCny
                    if (context.approvalPolicy.pauseOnBudgetLimit && !bypass && cap > 0.0 && (context.spentCny + videoEstimatedCostCny) > cap) {
                        val approval = AgentApprovalRequest(
                            id = "appr_budget_${executedTools.size}",
                            kind = ApprovalKind.BUDGET_LIMIT,
                            title = "视频渲染预计超出预算上限",
                            description = "预计花费 ¥$videoEstimatedCostCny，超过上限 ¥$cap",
                            estimatedCostCny = videoEstimatedCostCny,
                            currentSpentCny = context.spentCny,
                            budgetCapCny = cap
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
                    payloadJson = "{}"
                )
            }
        }

        private fun spec(name: String, title: String) = AgentToolSpec(
            name = name,
            displayTitle = title,
            description = title,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )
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

        // 1) Must pause after generate_character_portraits for user approval
        val pausedState = core.sessionState.value
        assertFalse(pausedState.isRunning)
        assertEquals("proj_snow_city", pausedState.projectId)
        assertNotNull(pausedState.pendingApproval)
        assertEquals(ApprovalKind.CHARACTER_PORTRAITS, pausedState.pendingApproval?.kind)
        assertEquals(
            listOf("import_novel_text", "build_story_bible", "generate_character_portraits"),
            executor.executedTools.map { it.first }
        )

        // 2) User approves portraits -> autonomous pipeline resumes all the way to MP4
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

        // 3) Verify session persisted to disk cleanly
        val reloaded = sessionStore.loadSession(finalState.sessionId)
        assertNotNull(reloaded)
        assertEquals(finalState.latestPreviewVideoPath, reloaded?.latestPreviewVideoPath)
        assertEquals(finalState.messages.size, reloaded?.messages?.size)
    }

    @Test
    fun budgetCapPause_andResumeAfterRaisingBudget() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("budget_pause")
        val slotStore = setupSlotStoreWithDirectorKey(filesDir)
        // Default budgetCapCny is 200.0; set a lower cap of 50.0 while chapter costs 120.0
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
                    // After user raises budget and approves:
                    AgentLlmTurnResult(
                        content = "预算已提高并获批，继续渲染视频。",
                        toolCalls = listOf(
                            AgentLlmToolCall("b2", "generate_chapter_videos", """{"chapter_number":1,"bypass_budget_pause":true}""")
                        )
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

        // User raises budget cap and approves
        core.updateApprovalPolicy(paused.approvalPolicy.copy(budgetCapCny = 300.0))
        core.respondToApproval(requestId = paused.pendingApproval?.id.orEmpty(), approved = true)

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
                    // User rejects with feedback -> Director regenerates with feedback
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
                    // User approves second version -> Director finishes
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

        // Reject with concrete feedback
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

        // Approve v2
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
    fun modelSlotStore_roundTripPersistence_neverWritesPlaintextApiKeyToRegistryJson() = runTest {
        val filesDir = tempFolder.newFolder("slot_store_rt")
        val cipher = FakeSecretCipher()
        val store = AgentModelSlotStore(filesDir = filesDir, cipher = cipher)

        // Verify default approval policy matches mandatory defaults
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
        store.upsertProfile(profile, apiKey = secretKey)
        store.assignSlot(AgentModelSlot.DIRECTOR, profile.id)
        store.saveApprovalPolicy(defaultPolicy.copy(budgetCapCny = 350.0))

        // Verify plaintext API key NEVER appears in agent_model_registry.json
        val rawRegistryJson = File(filesDir, AgentModelSlotStore.REGISTRY_FILE_NAME).readText(Charsets.UTF_8)
        assertFalse("Plaintext API key leaked into JSON!", rawRegistryJson.contains(secretKey))

        // Reload in a brand-new store instance
        val reloadedStore = AgentModelSlotStore(filesDir = filesDir, cipher = cipher)
        val reloadedProfile = reloadedStore.resolveProfile(AgentModelSlot.DIRECTOR)
        assertNotNull(reloadedProfile)
        assertEquals("deepseek-chat", reloadedProfile?.modelName)
        assertEquals(secretKey, reloadedStore.getApiKey("alias_deepseek_main"))
        assertEquals(350.0, reloadedStore.loadApprovalPolicy().budgetCapCny, 0.001)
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
