package com.huangguo.drama.agent

import com.huangguo.drama.data.local.SecretCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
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

@OptIn(ExperimentalCoroutinesApi::class)
class NovelAgentCoreStateMachineTest {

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

    private class LambdaLlmBackend(
        private val onComplete: suspend (
            profile: AgentModelProfile,
            apiKey: String,
            messages: List<AgentLlmMessage>,
            tools: List<AgentToolSpec>
        ) -> AgentLlmTurnResult
    ) : AgentLlmBackend {
        val recordedMessages = mutableListOf<List<AgentLlmMessage>>()

        override suspend fun completeWithTools(
            profile: AgentModelProfile,
            apiKey: String,
            messages: List<AgentLlmMessage>,
            tools: List<AgentToolSpec>
        ): AgentLlmTurnResult {
            recordedMessages.add(messages)
            return onComplete(profile, apiKey, messages, tools)
        }

        override suspend fun inspectImageWithVision(
            profile: AgentModelProfile,
            apiKey: String,
            imageFile: File,
            expectedDescription: String
        ): VisionInspectionResult = VisionInspectionResult(
            passed = true,
            score = 95,
            summary = "ok"
        )
    }

    private class LambdaToolExecutor(
        private val onExecute: suspend (
            toolName: String,
            argsJson: String,
            context: ToolExecutionContext
        ) -> AgentToolExecutionResult
    ) : NovelToolExecutor {
        val executedTools = mutableListOf<Triple<String, String, ToolExecutionContext>>()

        override fun toolSpecs(): List<AgentToolSpec> = RepositoryNovelToolExecutor.DEFAULT_TOOL_SPECS

        override suspend fun execute(
            toolName: String,
            argsJson: String,
            context: ToolExecutionContext
        ): AgentToolExecutionResult {
            executedTools.add(Triple(toolName, argsJson, context))
            return onExecute(toolName, argsJson, context)
        }
    }

    private suspend fun setupSlotStore(filesDir: File): AgentModelSlotStore {
        val store = AgentModelSlotStore(filesDir = filesDir, cipher = FakeSecretCipher())
        val profile = AgentModelProfile(
            id = "director_sm_test",
            name = "Director Test",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            baseUrl = "https://api.example.com/v1",
            modelName = "deepseek-chat",
            apiKeyAlias = AgentModelSlotStore.ALIAS_DIRECTOR_KEY
        )
        store.upsertProfile(profile, apiKey = "sk-state-machine-test-key")
        store.assignSlot(AgentModelSlot.DIRECTOR, profile.id)
        return store
    }

    @Test
    fun sameSessionShortNovel_clearsStaleAttachedNovelFilePath() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("short_novel_override")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val observedAttachedPaths = mutableListOf<String?>()
        val callCount = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (callCount.incrementAndGet()) {
                1 -> AgentLlmTurnResult(
                    content = "读取大文件小说状态",
                    toolCalls = listOf(AgentLlmToolCall("call_1", "get_project_status", "{}"))
                )
                2 -> AgentLlmTurnResult(content = "第一轮完成。")
                3 -> AgentLlmTurnResult(
                    content = "导入新的短小说",
                    toolCalls = listOf(AgentLlmToolCall("call_2", "import_novel_text", """{"title":"新短篇","novel_text":"第一章 短篇正文"}"""))
                )
                else -> AgentLlmTurnResult(content = "第二轮完成。")
            }
        }
        val executor = LambdaToolExecutor { toolName, _, context ->
            observedAttachedPaths.add(context.attachedNovelFilePath)
            AgentToolExecutionResult(
                ok = true,
                summary = "执行 $toolName 成功",
                payloadJson = buildJsonObject { put("ok", true) }.toString()
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        // 第一轮：附带超过 2000 字的大篇幅小说 -> 会落盘并设置 attachedNovelFilePath
        val largeNovel = "第一章 长篇雪夜\n" + "大雪纷飞，寒风呼啸。".repeat(300)
        assertTrue(largeNovel.length > 2_000)
        core.sendUserMessage(
            text = "先看看这篇长篇",
            attachedNovelTitle = "长篇旧作",
            attachedNovelText = largeNovel
        )
        assertEquals(1, observedAttachedPaths.size)
        assertNotNull(observedAttachedPaths[0])

        // 第二轮：同会话发送新的短篇小说（<=2000 字），必须清空过期 attachedNovelFilePath
        val shortNovel = "第一章 新的短篇\n他推开门说：“这是全新的短小说。”"
        assertTrue(shortNovel.length <= 2_000)
        core.sendUserMessage(
            text = "改用这篇新的短小说导入",
            attachedNovelTitle = "新短篇",
            attachedNovelText = shortNovel
        )

        assertEquals(2, observedAttachedPaths.size)
        assertNull("同会话发送短小说时不应残留旧 attachedNovelFilePath", observedAttachedPaths[1])
        assertNull(core.sessionState.value.attachedNovelFilePath)
    }

    @Test
    fun waitingApproval_sendingNewUserMessage_clearsPendingApprovalAndConvergesWaitingTools() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("waiting_approval_cleanup")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val turn = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (turn.incrementAndGet()) {
                1 -> AgentLlmTurnResult(
                    content = "生成角色定妆照。",
                    toolCalls = listOf(AgentLlmToolCall("portrait_1", "generate_character_portraits", "{}"))
                )
                else -> AgentLlmTurnResult(content = "已按你的新指令重新开始处理。")
            }
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(
                ok = true,
                summary = "角色定妆照已生成，等待确认",
                payloadJson = buildJsonObject { put("awaiting_approval", true) }.toString(),
                approvalRequest = AgentApprovalRequest(
                    id = "appr_wait_1",
                    kind = ApprovalKind.CHARACTER_PORTRAITS,
                    title = "请确认角色定妆照",
                    description = "请审阅角色定妆照",
                    metadataJson = buildJsonObject { put("project_id", "proj_1") }.toString()
                )
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("生成角色定妆照")
        val pausedState = core.sessionState.value
        assertNotNull(pausedState.pendingApproval)
        val waitingBefore = pausedState.messages
            .flatMap { it.toolInvocations }
            .count { it.status == ToolCallStatus.WAITING_APPROVAL }
        assertEquals(1, waitingBefore)

        // 用户未点击审批，直接发送新消息 -> 应清理 pendingApproval 与 WAITING_APPROVAL 工具态
        core.sendUserMessage("不用定妆照了，先帮我检查项目状态")

        val afterState = core.sessionState.value
        assertFalse(afterState.isRunning)
        assertNull("发送新消息后 pendingApproval 必须清空", afterState.pendingApproval)
        val allInvocations = afterState.messages.flatMap { it.toolInvocations }
        assertTrue(
            "不应残留任何 WAITING_APPROVAL 工具调用",
            allInvocations.none { it.status == ToolCallStatus.WAITING_APPROVAL }
        )
        val converged = allInvocations.firstOrNull { it.id == "portrait_1" }
        assertNotNull(converged)
        assertEquals(ToolCallStatus.FAILED, converged?.status)
    }

    @Test
    fun pauseRun_duringActiveLoopAndPolicyUpdate_preventsStaleOverwrite() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("pause_race_and_policy")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val toolStarted = CompletableDeferred<Unit>()
        val releaseTool = CompletableDeferred<Unit>()
        val llmStep = AtomicInteger(0)

        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (llmStep.incrementAndGet()) {
                1 -> AgentLlmTurnResult(
                    content = "开始执行耗时工具。",
                    toolCalls = listOf(AgentLlmToolCall("slow_1", "build_story_bible", "{}"))
                )
                else -> AgentLlmTurnResult(content = "如果被暂停，这段回复绝不应写入状态。")
            }
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            toolStarted.complete(Unit)
            releaseTool.await()
            AgentToolExecutionResult(
                ok = true,
                summary = "耗时工具完成",
                payloadJson = buildJsonObject { put("ok", true) }.toString()
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        val runJob = launch(dispatcher) {
            core.sendUserMessage("执行耗时任务")
        }
        toolStarted.await()
        assertTrue(core.sessionState.value.isRunning)

        // 在工具执行期间触发暂停
        core.pauseRun()
        releaseTool.complete(Unit)
        runJob.join()

        val stateAfterPause = core.sessionState.value
        assertFalse(stateAfterPause.isRunning)
        assertEquals(1, llmStep.get())
        val slowInv = stateAfterPause.messages
            .flatMap { it.toolInvocations }
            .firstOrNull { it.id == "slow_1" }
        assertNotNull(slowInv)
        assertEquals(ToolCallStatus.FAILED, slowInv?.status)
        assertTrue(stateAfterPause.messages.none { it.content.contains("绝不应写入状态") })

        // 验证并发/连续 updateApprovalPolicy 不会出现旧快照覆盖新策略
        val policy1 = AgentApprovalPolicy(
            pauseAfterCharacterPortraits = false,
            pauseOnBudgetLimit = true,
            pauseAfterChapterStoryboard = true,
            budgetCapCny = 120.0
        )
        val policy2 = AgentApprovalPolicy(
            pauseAfterCharacterPortraits = true,
            pauseOnBudgetLimit = false,
            pauseAfterChapterStoryboard = false,
            budgetCapCny = 580.0
        )
        core.updateApprovalPolicy(policy1)
        core.updateApprovalPolicy(policy2)

        assertEquals(580.0, core.sessionState.value.approvalPolicy.budgetCapCny, 0.001)
        assertFalse(core.sessionState.value.approvalPolicy.pauseOnBudgetLimit)
        val persisted = sessionStore.loadSession(core.sessionState.value.sessionId)
        assertNotNull(persisted)
        assertEquals(580.0, persisted?.approvalPolicy?.budgetCapCny ?: 0.0, 0.001)
    }

    @Test
    fun consecutiveToolFailures_tripsCircuitBreakerAtFourInsteadOfMaxIterations() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("circuit_breaker_tools")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val llmCalls = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            val n = llmCalls.incrementAndGet()
            AgentLlmTurnResult(
                content = "尝试第 $n 次调用工具",
                toolCalls = listOf(AgentLlmToolCall("fail_call_$n", "build_story_bible", "{}"))
            )
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(
                ok = false,
                summary = "模拟上游脚本接口 503",
                payloadJson = buildJsonObject { put("error", "503") }.toString()
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            maxToolIterations = 32
        )

        core.sendUserMessage("开始构建故事圣经")

        val finalState = core.sessionState.value
        assertFalse(finalState.isRunning)
        assertEquals(NovelAgentCore.MAX_CONSECUTIVE_FAILURES, llmCalls.get())
        assertEquals(NovelAgentCore.MAX_CONSECUTIVE_FAILURES, executor.executedTools.size)
        assertEquals("连续失败已熔断", finalState.activeStatusText)
        val lastMsg = finalState.messages.lastOrNull()
        assertNotNull(lastMsg)
        assertTrue(lastMsg?.content.orEmpty().contains("熔断"))
        assertTrue(lastMsg?.content.orEmpty().contains("503"))
    }

    @Test
    fun consecutiveLlmFailures_tripsCircuitBreakerAtFour() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("circuit_breaker_llm")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val llmAttempts = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            llmAttempts.incrementAndGet()
            throw IllegalStateException("gateway_timeout_504")
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(ok = true, summary = "ok", payloadJson = "{}")
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            maxToolIterations = 32
        )

        core.sendUserMessage("开始制作")

        val finalState = core.sessionState.value
        assertFalse(finalState.isRunning)
        assertEquals(NovelAgentCore.MAX_CONSECUTIVE_FAILURES, llmAttempts.get())
        assertEquals("连续失败已熔断", finalState.activeStatusText)
        assertTrue(finalState.messages.last().content.contains("gateway_timeout_504"))
    }

    @Test
    fun duplicateToolCallIds_areDeduplicatedWithoutOverwritingStatus() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("dedup_tool_call_id")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val turn = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (turn.incrementAndGet()) {
                1 -> AgentLlmTurnResult(
                    content = "并行调用两个工具，但模型返回了重复的 tool_call_id。",
                    toolCalls = listOf(
                        AgentLlmToolCall("dup_id", "get_project_status", """{"step":1}"""),
                        AgentLlmToolCall("dup_id", "read_chapter_source", """{"chapter_number":1}""")
                    )
                )
                else -> AgentLlmTurnResult(content = "两个工具都已完成。")
            }
        }
        val executor = LambdaToolExecutor { toolName, _, _ ->
            AgentToolExecutionResult(
                ok = true,
                summary = "结果:$toolName",
                payloadJson = buildJsonObject { put("tool", toolName) }.toString()
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("检查状态并读取第一章")

        val stepMsg = core.sessionState.value.messages.firstOrNull { it.toolInvocations.isNotEmpty() }
        assertNotNull(stepMsg)
        val invocations = stepMsg?.toolInvocations.orEmpty()
        assertEquals(2, invocations.size)
        assertEquals(2, invocations.map { it.id }.toSet().size)
        assertEquals("dup_id", invocations[0].id)
        assertEquals("dup_id_dup2", invocations[1].id)
        assertEquals("结果:get_project_status", invocations[0].summary)
        assertEquals("结果:read_chapter_source", invocations[1].summary)
    }

    @Test
    fun cancellationException_fromLlmAndTool_isPropagatedNotSwallowed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir1 = tempFolder.newFolder("cancel_llm")
        val slotStore1 = setupSlotStore(filesDir1)
        val sessionStore1 = AgentSessionStore(filesDir1)

        val cancelLlm = LambdaLlmBackend { _, _, _, _ ->
            throw CancellationException("external_llm_cancel")
        }
        val noopExecutor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(ok = true, summary = "ok", payloadJson = "{}")
        }
        val core1 = NovelAgentCore(
            modelSlotStore = slotStore1,
            sessionStore = sessionStore1,
            llmBackend = cancelLlm,
            toolExecutor = noopExecutor,
            ioDispatcher = dispatcher
        )

        var caughtFromLlm = false
        try {
            core1.sendUserMessage("触发 LLM 取消")
            fail("CancellationException from LLM must be propagated")
        } catch (ce: CancellationException) {
            caughtFromLlm = true
            assertEquals("external_llm_cancel", ce.message)
        }
        assertTrue(caughtFromLlm)
        assertFalse(core1.sessionState.value.isRunning)

        // 工具层抛出 CancellationException 也必须透传并收敛悬挂工具态
        val filesDir2 = tempFolder.newFolder("cancel_tool")
        val slotStore2 = setupSlotStore(filesDir2)
        val sessionStore2 = AgentSessionStore(filesDir2)
        val oneShotLlm = LambdaLlmBackend { _, _, _, _ ->
            AgentLlmTurnResult(
                content = "调用工具",
                toolCalls = listOf(AgentLlmToolCall("tc_cancel", "build_story_bible", "{}"))
            )
        }
        val cancelExecutor = LambdaToolExecutor { _, _, _ ->
            throw CancellationException("external_tool_cancel")
        }
        val core2 = NovelAgentCore(
            modelSlotStore = slotStore2,
            sessionStore = sessionStore2,
            llmBackend = oneShotLlm,
            toolExecutor = cancelExecutor,
            ioDispatcher = dispatcher
        )

        var caughtFromTool = false
        try {
            core2.sendUserMessage("触发工具取消")
            fail("CancellationException from tool must be propagated")
        } catch (ce: CancellationException) {
            caughtFromTool = true
            assertEquals("external_tool_cancel", ce.message)
        }
        assertTrue(caughtFromTool)
        assertFalse(core2.sessionState.value.isRunning)
        val inv = core2.sessionState.value.messages.flatMap { it.toolInvocations }.firstOrNull { it.id == "tc_cancel" }
        assertNotNull(inv)
        assertEquals(ToolCallStatus.FAILED, inv?.status)
    }

    @Test
    fun skillCatalogProvider_injectsCatalogIntoSystemPrompt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("skill_catalog")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val llm = LambdaLlmBackend { _, _, _, _ ->
            AgentLlmTurnResult(content = "已收到技能目录。")
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(ok = true, summary = "ok", payloadJson = "{}")
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            skillCatalogProvider = {
                "- cinema-storyboard: 16:9 真人电影分镜规范\n- dialogue-fidelity: 原著对白逐句核验"
            }
        )

        core.sendUserMessage("帮我规划第一章分镜")

        assertEquals(1, llm.recordedMessages.size)
        val systemMsg = llm.recordedMessages.first().firstOrNull { it.role == "system" }
        assertNotNull(systemMsg)
        val sysContent = systemMsg?.content.orEmpty()
        assertTrue(sysContent.contains("【可用技能目录】"))
        assertTrue(sysContent.contains("cinema-storyboard: 16:9 真人电影分镜规范"))
        assertTrue(sysContent.contains("dialogue-fidelity"))
    }

    @Test
    fun contextCompactor_runsOnlyOnManualRequestAndPreservesPersistedHistory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("context_compactor")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val seedMessages = (1..8).map { idx ->
            AgentChatMessage(
                id = "seed_$idx",
                role = if (idx % 2 == 1) AgentMessageRole.USER else AgentMessageRole.ASSISTANT,
                content = "历史消息第 $idx 条"
            )
        }
        val initialSession = AgentSessionState(
            sessionId = "sess_compact_test",
            projectTitle = "雪夜孤城",
            messages = seedMessages
        )

        val compactorInvocations = AtomicInteger(0)
        val observedContextHints = mutableListOf<String>()
        val customCompactor: (List<AgentChatMessage>, String) -> List<AgentChatMessage> = { msgs, hint ->
            compactorInvocations.incrementAndGet()
            observedContextHints.add(hint)
            if (msgs.size > 3) {
                listOf(
                    AgentChatMessage(
                        id = "summary_msg",
                        role = AgentMessageRole.SYSTEM,
                        content = "压缩摘要(${msgs.size - 2}条历史)"
                    )
                ) + msgs.takeLast(2)
            } else {
                msgs
            }
        }

        val llm = LambdaLlmBackend { _, _, _, _ ->
            AgentLlmTurnResult(content = "收到压缩后的上下文。")
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(ok = true, summary = "ok", payloadJson = "{}")
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            initialSession = initialSession,
            contextCompactor = customCompactor
        )

        core.sendUserMessage("请继续第 2 章")
        assertEquals(0, compactorInvocations.get())
        val sentToLlm = llm.recordedMessages.single()
        assertEquals(10, sentToLlm.size)
        assertEquals(seedMessages.map { it.content }, sentToLlm.drop(1).dropLast(1).map { it.content })
        assertEquals("请继续第 2 章", sentToLlm.last().content)

        val fullHistory = core.sessionState.value.messages
        assertTrue(core.compactContextNow())
        assertEquals(1, compactorInvocations.get())
        assertEquals(listOf("雪夜孤城"), observedContextHints)
        assertEquals(fullHistory, core.sessionState.value.messages)
        assertEquals(fullHistory, sessionStore.loadSession("sess_compact_test")?.messages)
        val compactedRequest = core.buildLlmConversation(core.sessionState.value)
        assertEquals(4, compactedRequest.size)
        assertTrue(compactedRequest[1].content.orEmpty().contains("压缩摘要"))

        assertFalse(core.compactContextNow())
        assertEquals(2, compactorInvocations.get())
        assertEquals(fullHistory, core.sessionState.value.messages)
        core.sendUserMessage("继续下一章")
        assertEquals(2, compactorInvocations.get())
        assertEquals(compactedRequest.drop(1) + AgentLlmMessage(role = "user", content = "继续下一章"),
            llm.recordedMessages.last().drop(1))
        assertEquals(fullHistory, core.sessionState.value.messages.take(fullHistory.size))
        assertEquals(core.sessionState.value.messages, sessionStore.loadSession("sess_compact_test")?.messages)
        val persisted = requireNotNull(sessionStore.loadSession("sess_compact_test"))
        assertNotNull(persisted.compactedContext)
        assertEquals(core.buildLlmConversation(core.sessionState.value), core.buildLlmConversation(persisted))
        val differentSession = core.sessionState.value.copy(sessionId = "other_session")
        assertEquals(differentSession.messages.size + 1, core.buildLlmConversation(differentSession).size)
    }

    @Test
    fun directorManualTargetIsConfigurableAndNeverLimitsNormalRequests() = runTest {
        val dir = tempFolder.newFolder()
        val slots = setupSlotStore(dir)
        val director = checkNotNull(slots.resolveProfile(AgentModelSlot.DIRECTOR))
        slots.upsertProfile(director.copy(manualCompactionMaxChars = 240_000))
        val store = AgentSessionStore(dir)
        val history = (1..24).map { index ->
            AgentChatMessage("history_$index",
                if (index % 2 == 1) AgentMessageRole.USER else AgentMessageRole.ASSISTANT,
                "历史第${index}条：" + "原文".repeat(1_500))
        }
        val llm = LambdaLlmBackend { _, _, _, _ -> AgentLlmTurnResult("收到") }
        val core = NovelAgentCore(slots, store, llm,
            LambdaToolExecutor { _, _, _ -> error("Unexpected tool") },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            initialSession = AgentSessionState("manual_target", messages = history))

        assertTrue(AgentContextCompactor.estimateChars(history) > 48_000)
        core.sendUserMessage("继续")
        assertEquals(history.map { it.content }, llm.recordedMessages.single().drop(1).dropLast(1).map { it.content })
        val fullHistory = core.sessionState.value.messages
        assertFalse(core.compactContextNow())
        assertEquals(fullHistory.size + 1, core.buildLlmConversation(core.sessionState.value).size)

        slots.upsertProfile(director.copy(manualCompactionMaxChars = 40_000))
        assertTrue(core.compactContextNow())
        val compacted = core.buildLlmConversation(core.sessionState.value)
        assertTrue(compacted[1].content.orEmpty().contains(AgentContextCompactor.SUMMARY_HEADER))
        assertTrue(compacted.drop(1).sumOf { it.content.orEmpty().length } <= 40_000)
        assertEquals(fullHistory, core.sessionState.value.messages)
        assertEquals(fullHistory, store.loadSession("manual_target")?.messages)

        core.sendUserMessage("压缩后新增内容" + "新".repeat(45_000))
        val nextRequest = llm.recordedMessages.last()
        assertEquals(compacted.drop(1), nextRequest.drop(1).dropLast(1))
        assertTrue(nextRequest.last().content.orEmpty().endsWith("新".repeat(45_000)))
        assertTrue(nextRequest.drop(1).sumOf { it.content.orEmpty().length } > 40_000)
        assertEquals(fullHistory, core.sessionState.value.messages.take(fullHistory.size))
        assertEquals(core.sessionState.value.messages, store.loadSession("manual_target")?.messages)
    }

    @Test
    fun manualCompactionKeepsOldNativeReplayAndFullToolArgumentsOnDisk() = runTest {
        val dir = tempFolder.newFolder()
        val store = AgentSessionStore(dir)
        val args = """{"source":"${"原文".repeat(20_000)}","path":"/books/chapter/source.txt"}"""
        val replay = AgentNativeReplay(AgentProviderKind.GEMINI, listOf(buildJsonObject {
            put("thoughtSignature", "signed-history")
        }))
        val history = listOf(
            AgentChatMessage("old_user", AgentMessageRole.USER, "读取原文"),
            AgentChatMessage("old_tool", AgentMessageRole.ASSISTANT, "", nativeReplay = replay,
                toolInvocations = listOf(AgentToolInvocation("read", "read_chapter_source", "读取", args,
                    ToolCallStatus.SUCCEEDED)))
        ) + (1..12).map { index ->
            AgentChatMessage("later_$index", if (index % 2 == 1) AgentMessageRole.USER else AgentMessageRole.ASSISTANT,
                "后续消息 $index")
        }
        val session = AgentSessionState("signed_history", messages = history)
        val core = NovelAgentCore(setupSlotStore(dir), store,
            LambdaLlmBackend { _, _, _, _ -> AgentLlmTurnResult("收到") },
            LambdaToolExecutor { _, _, _ -> AgentToolExecutionResult(true, "完成", "{}") },
            ioDispatcher = StandardTestDispatcher(testScheduler), initialSession = session,
            contextCompactor = { messages, _ -> messages.takeLast(2) })

        assertTrue(core.compactContextNow())
        assertEquals(history, core.sessionState.value.messages)
        val reloaded = checkNotNull(store.loadSession(session.sessionId))
        assertEquals(history, reloaded.messages)
        assertEquals(replay, reloaded.messages[1].nativeReplay)
        assertEquals(args, reloaded.messages[1].toolInvocations.single().argumentsJson)
        assertEquals(history.takeLast(2).map { it.content }, core.buildLlmConversation(core.sessionState.value).drop(1).map { it.content })
    }

    @Test
    fun oversizedNewToolCallExecutesWithFullArguments() = runTest {
        val dir = tempFolder.newFolder()
        val slots = setupSlotStore(dir)
        val store = AgentSessionStore(dir)
        val args = """{"custom_text":"${"原文".repeat(26_000)}"}"""
        val tool = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER
        val llm = LambdaLlmBackend { _, _, messages, _ ->
            if (messages.none { it.role == "tool" }) {
                AgentLlmTurnResult("", toolCalls = listOf(AgentLlmToolCall("new", tool, args)))
            } else AgentLlmTurnResult("已完成")
        }
        val executor = LambdaToolExecutor { _, _, _ -> AgentToolExecutionResult(true, "已改编第一话", "{}") }
        val core = NovelAgentCore(slots, store, llm, executor, ioDispatcher = StandardTestDispatcher(testScheduler))
        core.sendUserMessage("改编第一话")
        assertEquals(args, executor.executedTools.single().second)
        assertEquals(2, llm.recordedMessages.size)
        val request = llm.recordedMessages.last()
        assertEquals(args, request.flatMap { it.toolCalls }.single().argumentsJson)
        assertEquals("new", request.single { it.role == "tool" }.toolCallId)
        assertEquals("已完成", core.sessionState.value.messages.last().content)
    }

    @Test
    fun legacyBudgetApprovalCannotDispatchSavedTools() = runTest {
        val dir = tempFolder.newFolder()
        val slots = setupSlotStore(dir)
        val store = AgentSessionStore(dir)
        val args = """{"custom_text":"${"原文".repeat(26_000)}"}"""
        val tool = NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER
        val executor = LambdaToolExecutor { _, _, _ -> error("Legacy budget approvals must not execute tools") }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val saved = AgentToolInvocation("old", tool, "改编", args, ToolCallStatus.WAITING_APPROVAL)
        val pending = AgentApprovalRequest("confirm", ApprovalKind.BUDGET_LIMIT, "额度", "继续", saved.id)
        val session = AgentSessionState("legacy", pendingApproval = pending, messages = listOf(
            AgentChatMessage("turn", AgentMessageRole.ASSISTANT, "", toolInvocations = listOf(saved))))
        val resumed = LambdaLlmBackend { _, _, _, _ -> AgentLlmTurnResult("收到") }
        val restarted = NovelAgentCore(slots, store, resumed, executor, ioDispatcher = dispatcher, initialSession = session)
        restarted.respondToApproval(pending.id, true)
        assertTrue(executor.executedTools.isEmpty())
        assertTrue(resumed.recordedMessages.isEmpty())
        assertEquals(ToolCallStatus.FAILED, restarted.sessionState.value.messages.first().toolInvocations.single().status)
        assertEquals(args, restarted.sessionState.value.messages.first().toolInvocations.single().argumentsJson)
    }

    @Test
    fun parallelLongReadsFitOneSignedTurnAndEveryResultHasAContinuation() = runTest {
        val dir = tempFolder.newFolder()
        val calls = (1..4).map { AgentLlmToolCall("read$it", "read_chapter_source", """{"chapter_number":$it}""") }
        val replay = AgentNativeReplay(AgentProviderKind.GEMINI, listOf(buildJsonObject {
            put("thoughtSignature", "s".repeat(18_000))
        }))
        val llm = LambdaLlmBackend { _, _, messages, _ ->
            if (messages.none { it.role == "tool" }) AgentLlmTurnResult("", toolCalls = calls, nativeReplay = replay)
            else AgentLlmTurnResult("收到")
        }
        val executor = LambdaToolExecutor { _, arguments, context ->
            val number = requireNotNull(Json.parseToJsonElement(arguments).jsonObject.int("chapter_number"))
            val ep = com.huangguo.drama.domain.model.Episode("ep$number", "p", number, "标题", "",
                sourceNovelText = "第${number}章" + "原文".repeat(20_000))
            AgentToolExecutionResult(true, "已读取", chapterSourcePage(ep, 0, 0, context.pageBudgetChars).toString())
        }
        val core = NovelAgentCore(setupSlotStore(dir), AgentSessionStore(dir), llm, executor,
            ioDispatcher = StandardTestDispatcher(testScheduler),
            contextCompactor = { messages, title -> AgentContextCompactor.compact(messages, title).messages })
        core.sendUserMessage("读取四章")
        assertEquals(2, llm.recordedMessages.size)
        val request = llm.recordedMessages.last()
        assertEquals(replay, request.single { it.role == "assistant" }.nativeReplay)
        val results = request.filter { it.role == "tool" }
        assertEquals(calls.map { it.id }, results.map { it.toolCallId })
        results.forEachIndexed { i, result ->
            val page = Json.parseToJsonElement(requireNotNull(result.content)).jsonObject
            val text = page.str("source_novel_text")
            assertTrue(text.startsWith("第${i + 1}章"))
            assertEquals(text.length, page.int("next_offset"))
        }
    }

    @Test
    fun readingAnotherBookDoesNotRedirectNextToolOrPreview() = runTest {
        val dir = tempFolder.newFolder()
        val turns = ArrayDeque(listOf(
            AgentLlmToolCall("read", "read_chapter_source", """{"project_id":"b","chapter_number":1}"""),
            AgentLlmToolCall("next", "build_story_bible", "{}")))
        val llm = LambdaLlmBackend { _, _, _, _ ->
            if (turns.isEmpty()) AgentLlmTurnResult("完成") else AgentLlmTurnResult("", toolCalls = listOf(turns.removeFirst()))
        }
        val executor = LambdaToolExecutor { tool, _, _ ->
            if (tool == "read_chapter_source") AgentToolExecutionResult(true, "乙", """{"project_id":"b","project_title":"乙"}""",
                artifactPaths = listOf("b.mp4")) else AgentToolExecutionResult(true, "完成", "{}")
        }
        val core = NovelAgentCore(setupSlotStore(dir), AgentSessionStore(dir), llm, executor,
            ioDispatcher = StandardTestDispatcher(testScheduler), initialSession = AgentSessionState("chat", "a", "甲"))
        core.sendUserMessage("参考乙的第一章，继续制作甲")
        assertEquals(listOf("a", "a"), executor.executedTools.map { it.third.projectId })
        val state = core.sessionState.value
        assertEquals("a", state.projectId)
        assertEquals("甲", state.projectTitle)
    }

    @Test
    fun sendsDuringSessionLoadingNeverReachTheNextChatOrReplaceItsApproval() = runTest {
        for (coldStart in listOf(false, true)) {
            val dir = tempFolder.newFolder()
            val storeIo = StandardTestDispatcher(testScheduler)
            val store = AgentSessionStore(dir, ioDispatcher = storeIo)
            val request = AgentApprovalRequest("pending", ApprovalKind.CHARACTER_PORTRAITS, "定妆", "待确认")
            val target = AgentSessionState("session_b", "book_b", "乙", pendingApproval = request)
            store.saveSession(target)
            val llm = LambdaLlmBackend { _, _, _, _ -> AgentLlmTurnResult("已收到") }
            val core = NovelAgentCore(setupSlotStore(dir), store, llm,
                LambdaToolExecutor { _, _, _ -> error("unexpected tool") }, ioDispatcher = StandardTestDispatcher(testScheduler),
                initialSession = if (coldStart) null else AgentSessionState("session_a", "book_a", "甲"))
            val origin = core.sessionState.value
            val originalEpoch = core.currentSessionEpoch
            var acknowledged = false
            // Run up to the first I/O suspension. The test scheduler won't run its continuation
            // until we yield, even if the real I/O dispatcher has already read the file.
            val switch = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                assertTrue(if (coldStart) core.restoreLatestSessionIfAvailable() else core.loadSession(target.sessionId))
            }
            assertFalse(switch.isCompleted)
            assertFalse(core.isSessionReady(originalEpoch))
            assertEquals(origin.sessionId, core.sessionState.value.sessionId)
            for (novel in listOf(null, "长篇正文".repeat(800))) {
                val rejected = runCatching {
                    core.sendUserMessage("继续制作甲", attachedNovelText = novel,
                        expectedSessionId = origin.sessionId, expectedProjectId = origin.projectId,
                        expectedSessionEpoch = originalEpoch, onQueued = { acknowledged = true })
                }.exceptionOrNull()
                assertTrue(rejected is IllegalStateException)
            }
            switch.join()
            assertEquals(0, core.queuedMessageCount.value)
            for (state in listOf(core.sessionState.value, checkNotNull(store.loadSession(target.sessionId)))) {
                assertEquals(target.sessionId, state.sessionId)
                assertEquals(request.id, state.pendingApproval?.id)
                assertTrue(state.messages.isEmpty())
                assertTrue(state.attachedNovelFilePath.isNullOrBlank())
            }
            assertFalse(dir.walkTopDown().any { it.isFile && it.parentFile?.name == "attachments" })
            assertTrue(llm.recordedMessages.isEmpty())
            val staleEpoch = core.sessionEpochState.value
            assertTrue(core.isSessionReady(staleEpoch))
            assertTrue(core.loadSession(target.sessionId))
            assertFalse(core.isSessionReady(staleEpoch))
            assertTrue(core.isSessionReady(core.sessionEpochState.value))
            assertTrue(runCatching {
                core.sendUserMessage("旧文件选择器返回", expectedSessionId = target.sessionId,
                    expectedSessionEpoch = staleEpoch, onQueued = { acknowledged = true })
            }.isFailure)
            assertFalse(acknowledged)
            assertEquals(request.id, core.sessionState.value.pendingApproval?.id)
            core.sendUserMessage("在乙会话继续", onQueued = { acknowledged = true })
            assertTrue(acknowledged)
            assertEquals(1, llm.recordedMessages.size)
        }
    }

    @Test
    fun cancellationOfConsumerDiscardsUnconsumedQueuedInstructions() = runTest {
        val dir = tempFolder.newFolder()
        val entered = CompletableDeferred<Unit>()
        val llm = LambdaLlmBackend { _, _, _, _ ->
            if (entered.complete(Unit)) kotlinx.coroutines.awaitCancellation()
            AgentLlmTurnResult("完成")
        }
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val core = NovelAgentCore(setupSlotStore(dir), AgentSessionStore(dir), llm,
            LambdaToolExecutor { _, _, _ -> error("unexpected tool") }, ioDispatcher = dispatcher)
        val consumer = launch(dispatcher) { core.sendUserMessage("A") }
        entered.await()
        core.sendUserMessage("B")
        assertEquals(1, core.queuedMessageCount.value)
        consumer.cancel()
        consumer.join()
        assertEquals(0, core.queuedMessageCount.value)
        core.sendUserMessage("C")
        assertEquals(listOf("A", "C"), core.sessionState.value.messages.filter { it.role == AgentMessageRole.USER }.map { it.content })
        assertEquals(2, llm.recordedMessages.size)
    }

    @Test
    fun sendUserMessage_whileRunning_queuesAndDrainsInFifoOrder() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("message_queue")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val firstTurnEntered = CompletableDeferred<Unit>()
        val releaseFirstTurn = CompletableDeferred<Unit>()
        val llmTurn = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (llmTurn.incrementAndGet()) {
                1 -> {
                    firstTurnEntered.complete(Unit)
                    releaseFirstTurn.await()
                    AgentLlmTurnResult(content = "第一条指令完成。")
                }
                else -> AgentLlmTurnResult(content = "第二条排队指令完成。")
            }
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(ok = true, summary = "ok", payloadJson = "{}")
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        val job1 = launch(dispatcher) {
            core.sendUserMessage("第一条指令")
        }
        firstTurnEntered.await()

        // 运行期间发送第二条消息 -> 自动入队不丢失
        core.sendUserMessage("第二条排队指令")
        assertEquals(1, core.queuedMessageCount.value)

        // 放行第一条 -> 自动排空并顺序执行第二条
        releaseFirstTurn.complete(Unit)
        job1.join()

        assertEquals(0, core.queuedMessageCount.value)
        assertEquals(2, llmTurn.get())
        assertFalse(core.sessionState.value.isRunning)
        val contents = core.sessionState.value.messages.map { it.content }
        assertTrue(contents.contains("第一条指令"))
        assertTrue(contents.contains("第一条指令完成。"))
        assertTrue(contents.contains("第二条排队指令"))
        assertTrue(contents.contains("第二条排队指令完成。"))
    }

    @Test
    fun queuedMessage_afterRunPausesForApproval_isDrainedAndSupersedesApproval() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("queued_message_approval")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val firstTurnEntered = CompletableDeferred<Unit>()
        val releaseFirstTurn = CompletableDeferred<Unit>()
        val llmTurn = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            when (llmTurn.incrementAndGet()) {
                1 -> {
                    firstTurnEntered.complete(Unit)
                    releaseFirstTurn.await()
                    AgentLlmTurnResult(
                        content = "需要用户审批。",
                        toolCalls = listOf(AgentLlmToolCall("approval_call", "generate_character_portraits", "{}"))
                    )
                }
                else -> AgentLlmTurnResult(content = "已按排队的新指令完成。")
            }
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(
                ok = true,
                summary = "等待用户审批",
                payloadJson = buildJsonObject { put("awaiting_approval", true) }.toString(),
                approvalRequest = AgentApprovalRequest(
                    id = "queued_approval",
                    kind = ApprovalKind.CHARACTER_PORTRAITS,
                    title = "请审批角色定妆照",
                    description = "请审阅生成结果"
                )
            )
        }
        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        val firstJob = launch(dispatcher) { core.sendUserMessage("第一条指令") }
        firstTurnEntered.await()
        core.sendUserMessage("审批前排队的新指令")
        assertEquals(1, core.queuedMessageCount.value)

        releaseFirstTurn.complete(Unit)
        firstJob.join()

        val state = core.sessionState.value
        assertEquals(0, core.queuedMessageCount.value)
        assertEquals(2, llmTurn.get())
        assertNull("排队的新指令应取代并清除待审批请求", state.pendingApproval)
        assertTrue(state.messages.any { it.content == "审批前排队的新指令" })
        assertTrue(state.messages.any { it.content == "已按排队的新指令完成。" })
        val approvalInvocation = state.messages.flatMap { it.toolInvocations }
            .firstOrNull { it.id == "approval_call" }
        assertEquals(ToolCallStatus.FAILED, approvalInvocation?.status)
    }

    @Test
    fun defaultUnlimitedToolIterations_executesPast32StepsWithoutStopping() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val filesDir = tempFolder.newFolder("unlimited_tool_iterations")
        val slotStore = setupSlotStore(filesDir)
        val sessionStore = AgentSessionStore(filesDir)

        val targetToolSteps = 40
        val turn = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            val current = turn.incrementAndGet()
            if (current <= targetToolSteps) {
                AgentLlmTurnResult(
                    content = "继续第 $current 步",
                    toolCalls = listOf(
                        AgentLlmToolCall("step_$current", "build_story_bible", """{"step":$current}""")
                    )
                )
            } else {
                AgentLlmTurnResult(content = "全部 $targetToolSteps 步已自动完成。")
            }
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(
                ok = true,
                summary = "ok",
                payloadJson = buildJsonObject { put("ok", true) }.toString()
            )
        }

        val core = NovelAgentCore(
            modelSlotStore = slotStore,
            sessionStore = sessionStore,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher
        )

        core.sendUserMessage("全书自动提取故事圣经")

        val finalState = core.sessionState.value
        assertFalse(finalState.isRunning)
        assertEquals(targetToolSteps + 1, turn.get())
        assertEquals(targetToolSteps, executor.executedTools.size)
        assertEquals("已完成", finalState.activeStatusText)
        assertEquals("全部 $targetToolSteps 步已自动完成。", finalState.messages.last().content)
        assertFalse(core.buildSystemPrompt(finalState).contains("达到本轮工具步数上限"))
    }

    @Test
    fun explicitBindProject_updatesSessionAspectRatioClearsGrantsAndFeedsNextToolInSameTurn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("explicit_bind_success")
        val store = AgentSessionStore(dir)
        val turns = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            if (turns.incrementAndGet() == 1) {
                AgentLlmTurnResult(
                    content = "先绑定再改编",
                    toolCalls = listOf(
                        AgentLlmToolCall("bind_1", RepositoryNovelToolExecutor.TOOL_BIND_PROJECT, """{"project_id":"b"}"""),
                        AgentLlmToolCall("adapt_1", NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER, """{"chapter_number":1}""")
                    )
                )
            } else {
                AgentLlmTurnResult(content = "已切换到目标项目。")
            }
        }
        val executor = LambdaToolExecutor { tool, _, _ ->
            when (tool) {
                RepositoryNovelToolExecutor.TOOL_BIND_PROJECT -> AgentToolExecutionResult(
                    ok = true,
                    summary = "已绑定",
                    payloadJson = """{"session_id":"chat","has_active_project":true,"active_project_id":"b","project_id":"b","project_title":"乙","aspect_ratio":"16:9","binding_changed":true}"""
                )
                else -> AgentToolExecutionResult(true, "ok", """{"project_id":"b"}""")
            }
        }
        val core = NovelAgentCore(
            modelSlotStore = setupSlotStore(dir),
            sessionStore = store,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            initialSession = AgentSessionState(
                sessionId = "chat",
                projectId = "a",
                projectTitle = "甲",
                projectAspectRatio = "3:4",
                approvedStoryboards = mapOf("ep_a" to "v1")
            )
        )

        core.sendUserMessage("切换到乙并改编第一章")

        assertEquals(
            listOf(
                RepositoryNovelToolExecutor.TOOL_BIND_PROJECT to "a",
                NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER to "b"
            ),
            executor.executedTools.map { it.first to it.third.projectId }
        )
        val persisted = checkNotNull(store.loadSession("chat"))
        for (state in listOf(core.sessionState.value, persisted)) {
            assertEquals("b", state.projectId)
            assertEquals("乙", state.projectTitle)
            assertEquals("16:9", state.projectAspectRatio)
            assertTrue(state.approvedStoryboards.isEmpty())
        }
        val nextSystem = llm.recordedMessages.last().first { it.role == "system" }.content.orEmpty()
        assertTrue(nextSystem.contains("- active_project_id: b"))
        assertTrue(nextSystem.contains("16:9"))
    }

    @Test
    fun failedBindProject_stopsRemainingToolsAndPreservesPriorBinding() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("explicit_bind_failure")
        val store = AgentSessionStore(dir)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            AgentLlmTurnResult(
                content = "尝试切换项目",
                toolCalls = listOf(
                    AgentLlmToolCall("bind_bad", RepositoryNovelToolExecutor.TOOL_BIND_PROJECT, """{"project_id":"missing"}"""),
                    AgentLlmToolCall("adapt_skipped", NovelAgentComicTools.TOOL_ADAPT_COMIC_CHAPTER, """{"chapter_number":1}""")
                )
            )
        }
        val executor = LambdaToolExecutor { _, _, _ ->
            AgentToolExecutionResult(
                ok = false,
                summary = "未找到项目: missing",
                payloadJson = """{"error":"未找到项目: missing"}"""
            )
        }
        val core = NovelAgentCore(
            modelSlotStore = setupSlotStore(dir),
            sessionStore = store,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            initialSession = AgentSessionState(
                sessionId = "chat",
                projectId = "a",
                projectTitle = "甲",
                projectAspectRatio = "9:16",
                approvedStoryboards = mapOf("ep_a" to "v1")
            )
        )

        core.sendUserMessage("切换到 missing 并改编第一章")

        assertEquals(listOf(RepositoryNovelToolExecutor.TOOL_BIND_PROJECT), executor.executedTools.map { it.first })
        val persisted = checkNotNull(store.loadSession("chat"))
        for (state in listOf(core.sessionState.value, persisted)) {
            assertFalse(state.isRunning)
            assertEquals("a", state.projectId)
            assertEquals("甲", state.projectTitle)
            assertEquals("9:16", state.projectAspectRatio)
            assertEquals(mapOf("ep_a" to "v1"), state.approvedStoryboards)
            assertEquals("项目绑定失败，已停止", state.activeStatusText)
        }
        val invocations = core.sessionState.value.messages.flatMap { it.toolInvocations }
        val skipped = invocations.single { it.id == "adapt_skipped" }
        assertEquals(ToolCallStatus.FAILED, skipped.status)
        assertEquals("因项目绑定失败已跳过", skipped.summary)
        assertEquals(NovelAgentCore.SKIPPED_CIRCUIT_BREAKER_JSON, skipped.payloadJson)
        assertTrue(core.sessionState.value.messages.last().content.contains("项目绑定失败"))
    }

    @Test
    fun bindProjectDefaultPayloadAndUnboundStatusRead_doNotMutateBindingOrAspectRatio() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dir = tempFolder.newFolder("bind_guards")
        val store = AgentSessionStore(dir)
        val turns = AtomicInteger(0)
        val llm = LambdaLlmBackend { _, _, _, _ ->
            if (turns.incrementAndGet() == 1) {
                AgentLlmTurnResult(
                    content = "查询与异常返回检查",
                    toolCalls = listOf(
                        AgentLlmToolCall("status_1", RepositoryNovelToolExecutor.TOOL_GET_PROJECT_STATUS, """{"project_id":"b"}"""),
                        AgentLlmToolCall("bind_default", RepositoryNovelToolExecutor.TOOL_BIND_PROJECT, """{"project_id":"default_comic_project"}"""),
                        AgentLlmToolCall("list_1", NovelAgentComicTools.TOOL_LIST_COMIC_CHAPTERS, "{}")
                    )
                )
            } else {
                AgentLlmTurnResult(content = "完成")
            }
        }
        val executor = LambdaToolExecutor { tool, _, _ ->
            when (tool) {
                RepositoryNovelToolExecutor.TOOL_GET_PROJECT_STATUS -> AgentToolExecutionResult(
                    ok = true,
                    summary = "已读取",
                    payloadJson = """{"has_active_project":false,"active_project_id":"","resolved_project_id":"b","project_id":"b","project_title":"乙","aspect_ratio":"16:9"}"""
                )
                RepositoryNovelToolExecutor.TOOL_BIND_PROJECT -> AgentToolExecutionResult(
                    ok = true,
                    summary = "异常返回默认项目",
                    payloadJson = """{"project_id":"default_comic_project","project_title":"默认","aspect_ratio":"16:9"}"""
                )
                else -> AgentToolExecutionResult(true, "ok", "{}")
            }
        }
        val core = NovelAgentCore(
            modelSlotStore = setupSlotStore(dir),
            sessionStore = store,
            llmBackend = llm,
            toolExecutor = executor,
            ioDispatcher = dispatcher,
            initialSession = AgentSessionState(
                sessionId = "unbound_chat",
                projectId = "",
                projectTitle = "",
                projectAspectRatio = "3:4"
            )
        )

        core.sendUserMessage("先查一下乙")

        assertEquals(listOf("", "", ""), executor.executedTools.map { it.third.projectId })
        val persisted = checkNotNull(store.loadSession("unbound_chat"))
        for (state in listOf(core.sessionState.value, persisted)) {
            assertEquals("", state.projectId)
            assertEquals("", state.projectTitle)
            assertEquals("3:4", state.projectAspectRatio)
        }
    }
}
