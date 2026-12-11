package com.huangguo.drama.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * 长篇小说影视化自主导演 Agent 核心（ReAct 工具编排循环 + 审批门控 + 每步会话落盘）。
 */
class NovelAgentCore(
    private val modelSlotStore: AgentModelSlotStore,
    private val sessionStore: AgentSessionStore,
    private val llmBackend: AgentLlmBackend,
    private val toolExecutor: NovelToolExecutor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxToolIterations: Int = 32,
    initialSession: AgentSessionState? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val runMutex = Mutex()
    private val activeLoopJob = AtomicReference<Job?>(null)

    private val _sessionState = MutableStateFlow(
        initialSession ?: AgentSessionState(
            sessionId = newSessionId(),
            approvalPolicy = modelSlotStore.loadApprovalPolicy()
        )
    )
    val sessionState: StateFlow<AgentSessionState> = _sessionState.asStateFlow()

    suspend fun sendUserMessage(
        text: String,
        attachedNovelTitle: String? = null,
        attachedNovelText: String? = null
    ) {
        val cleanText = text.trim()
        val cleanNovel = attachedNovelText?.trim().orEmpty()
        if (cleanText.isEmpty() && cleanNovel.isEmpty()) return

        val composedUserContent = buildString {
            if (cleanText.isNotEmpty()) {
                append(cleanText)
            }
            if (cleanNovel.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                val titleLabel = attachedNovelTitle?.trim().orEmpty().ifBlank { "未命名小说" }
                append("【已附带完整原著小说：《$titleLabel》（共 ${cleanNovel.length} 字）】\n")
                append(cleanNovel)
            }
        }

        val userMessage = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.USER,
            content = composedUserContent
        )

        runMutex.withLock {
            updateAndPersist { current ->
                current.copy(
                    projectTitle = current.projectTitle.ifBlank { attachedNovelTitle?.trim().orEmpty() },
                    messages = current.messages + userMessage,
                    pendingApproval = null,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value,
                    updatedAtMs = System.currentTimeMillis()
                )
            }

            if (!ensureDirectorConfiguredOrGuideUser()) {
                return
            }

            executeAgentLoopLocked()
        }
    }

    suspend fun respondToApproval(
        requestId: String,
        approved: Boolean,
        userFeedback: String = ""
    ) {
        val cleanFeedback = userFeedback.trim()
        runMutex.withLock {
            val current = _sessionState.value
            val pending = current.pendingApproval
            if (pending == null || pending.id != requestId) {
                return
            }

            val updatedMessages = updateInvocationStatusInMessages(
                messages = current.messages,
                invocationId = pending.toolInvocationId,
                newStatus = if (approved) ToolCallStatus.SUCCEEDED else ToolCallStatus.FAILED,
                note = if (approved) {
                    "用户已批准${if (cleanFeedback.isNotEmpty()) "（备注：$cleanFeedback）" else ""}"
                } else {
                    "用户未通过${if (cleanFeedback.isNotEmpty()) "（反馈：$cleanFeedback）" else ""}"
                }
            )

            val decisionPrompt = buildApprovalDecisionPrompt(
                request = pending,
                approved = approved,
                feedback = cleanFeedback
            )
            val userDecisionMsg = AgentChatMessage(
                id = newMessageId(),
                role = AgentMessageRole.USER,
                content = decisionPrompt
            )

            updateAndPersist { state ->
                state.copy(
                    messages = updatedMessages + userDecisionMsg,
                    pendingApproval = null,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value,
                    activeStatusText = if (approved) "已收到确认，正在继续执行..." else "已收到修改意见，正在重新处理...",
                    updatedAtMs = System.currentTimeMillis()
                )
            }

            if (!ensureDirectorConfiguredOrGuideUser()) {
                return
            }

            executeAgentLoopLocked()
        }
    }

    fun pauseRun() {
        activeLoopJob.getAndSet(null)?.cancel(CancellationException("用户手动暂停了导演 Agent"))
        val current = _sessionState.value
        if (current.isRunning) {
            _sessionState.value = current.copy(
                isRunning = false,
                activeStatusText = "已暂停执行",
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    suspend fun updateApprovalPolicy(policy: AgentApprovalPolicy) {
        val safePolicy = policy.sanitized()
        modelSlotStore.saveApprovalPolicy(safePolicy)
        updateAndPersist { current ->
            current.copy(
                approvalPolicy = safePolicy,
                updatedAtMs = System.currentTimeMillis()
            )
        }
    }

    suspend fun switchProjectSession(projectId: String, title: String) {
        pauseRun()
        runMutex.withLock {
            val existing = sessionStore.findLatestSessionForProject(projectId)
            val next = existing?.copy(
                projectTitle = title.ifBlank { existing.projectTitle },
                isRunning = false,
                approvalPolicy = modelSlotStore.approvalPolicyState.value
            ) ?: AgentSessionState(
                sessionId = newSessionId(),
                projectId = projectId.trim(),
                projectTitle = title.trim(),
                approvalPolicy = modelSlotStore.approvalPolicyState.value
            )
            _sessionState.value = next
            sessionStore.saveSession(next)
        }
    }

    suspend fun loadSession(sessionId: String): Boolean {
        pauseRun()
        return runMutex.withLock {
            val loaded = sessionStore.loadSession(sessionId) ?: return@withLock false
            val normalized = loaded.copy(
                isRunning = false,
                approvalPolicy = modelSlotStore.approvalPolicyState.value
            )
            _sessionState.value = normalized
            true
        }
    }

    suspend fun createNewSession(
        projectId: String = "",
        projectTitle: String = ""
    ): AgentSessionState {
        pauseRun()
        return runMutex.withLock {
            val created = AgentSessionState(
                sessionId = newSessionId(),
                projectId = projectId.trim(),
                projectTitle = projectTitle.trim(),
                approvalPolicy = modelSlotStore.approvalPolicyState.value
            )
            _sessionState.value = created
            sessionStore.saveSession(created)
            created
        }
    }

    private suspend fun ensureDirectorConfiguredOrGuideUser(): Boolean {
        val directorPair = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR)
        val hasUsableDirector = directorPair != null &&
            (!directorPair.first.requiresApiKey || directorPair.second.isNotBlank())
        if (hasUsableDirector) return true

        val guidanceMsg = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.ASSISTANT,
            content = buildString {
                appendLine("当前尚未配置「总控导演（Director）」模型 API Key，无法启动自主导演 Agent。")
                appendLine("请前往右上角「模型设置」为「总控导演」槽位配置兼容 OpenAI Function Calling 的模型（如 DeepSeek、Gemini、GPT-4o 或 Claude 网关）并填入 API Key。")
                append("配置完成后，再发送指令即可一键全自动完成原著导入、故事圣经、定妆照审批、忠实分镜改编与 16:9 电影合成。")
            }
        )
        updateAndPersist { state ->
            state.copy(
                messages = state.messages + guidanceMsg,
                isRunning = false,
                activeStatusText = "待配置总控导演模型",
                updatedAtMs = System.currentTimeMillis()
            )
        }
        return false
    }

    private suspend fun executeAgentLoopLocked() {
        val directorPair = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR) ?: return
        val (directorProfile, directorApiKey) = directorPair
        val toolSpecs = toolExecutor.toolSpecs()
        val displayTitleByTool = toolSpecs.associate { it.name to it.displayTitle }

        updateAndPersist { state ->
            state.copy(
                isRunning = true,
                activeStatusText = "总控导演思考规划中...",
                updatedAtMs = System.currentTimeMillis()
            )
        }

        try {
            coroutineScope {
                val loopJob = launch(ioDispatcher) {
                    for (iteration in 0 until maxToolIterations) {
                        currentCoroutineContext().ensureActive()

                        val snapshot = _sessionState.value
                        val llmMessages = buildLlmConversation(snapshot)
                        updateStatusOnly("总控导演正在规划第 ${iteration + 1} 步...")

                        val turnResult = llmBackend.completeWithTools(
                            profile = directorProfile,
                            apiKey = directorApiKey,
                            messages = llmMessages,
                            tools = toolSpecs
                        )

                        currentCoroutineContext().ensureActive()

                        if (turnResult.toolCalls.isEmpty()) {
                            val finalAssistantMsg = AgentChatMessage(
                                id = newMessageId(),
                                role = AgentMessageRole.ASSISTANT,
                                content = turnResult.content.ifBlank { "本阶段制作任务已完成。" },
                                reasoningContent = turnResult.reasoningContent,
                                previewVideoPath = _sessionState.value.latestPreviewVideoPath
                            )
                            updateAndPersist { state ->
                                state.copy(
                                    messages = state.messages + finalAssistantMsg,
                                    isRunning = false,
                                    activeStatusText = "已完成",
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            }
                            return@launch
                        }

                        val assistantMessageId = newMessageId()
                        val initialInvocations = turnResult.toolCalls.map { call ->
                            AgentToolInvocation(
                                id = call.id,
                                toolName = call.name,
                                displayTitle = displayTitleByTool[call.name] ?: call.name,
                                argumentsJson = call.argumentsJson,
                                status = ToolCallStatus.PENDING
                            )
                        }

                        val assistantStepMessage = AgentChatMessage(
                            id = assistantMessageId,
                            role = AgentMessageRole.ASSISTANT,
                            content = turnResult.content,
                            reasoningContent = turnResult.reasoningContent,
                            toolInvocations = initialInvocations
                        )

                        updateAndPersist { state ->
                            state.copy(
                                messages = state.messages + assistantStepMessage,
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }

                        var pausedForApproval: AgentApprovalRequest? = null

                        for (call in turnResult.toolCalls) {
                            currentCoroutineContext().ensureActive()
                            val toolDisplay = displayTitleByTool[call.name] ?: call.name
                            val startedAt = System.currentTimeMillis()

                            updateToolInvocation(assistantMessageId, call.id) { inv ->
                                inv.copy(status = ToolCallStatus.RUNNING, startedAtMs = startedAt)
                            }
                            updateStatusOnly("正在执行：$toolDisplay...")

                            val currentState = _sessionState.value
                            val execResult = toolExecutor.execute(
                                toolName = call.name,
                                argsJson = call.argumentsJson,
                                context = ToolExecutionContext(
                                    sessionId = currentState.sessionId,
                                    projectId = currentState.projectId,
                                    approvalPolicy = currentState.approvalPolicy,
                                    spentCny = currentState.spentCny,
                                    onStatusUpdate = { status -> updateStatusOnly(status) }
                                )
                            )

                            val finishedAt = System.currentTimeMillis()
                            val approvalReq = execResult.approvalRequest?.copy(toolInvocationId = call.id)
                            val newStatus = when {
                                approvalReq != null -> ToolCallStatus.WAITING_APPROVAL
                                execResult.ok -> ToolCallStatus.SUCCEEDED
                                else -> ToolCallStatus.FAILED
                            }

                            val (boundProjectId, boundProjectTitle) = extractProjectBindingFromPayload(
                                payloadJson = execResult.payloadJson,
                                fallbackId = _sessionState.value.projectId,
                                fallbackTitle = _sessionState.value.projectTitle
                            )

                            updateAndPersist { state ->
                                val nextMessages = state.messages.map { msg ->
                                    if (msg.id != assistantMessageId) {
                                        msg
                                    } else {
                                        val nextInvocations = msg.toolInvocations.map { inv ->
                                            if (inv.id != call.id) {
                                                inv
                                            } else {
                                                inv.copy(
                                                    status = newStatus,
                                                    summary = execResult.summary,
                                                    payloadJson = execResult.payloadJson,
                                                    artifactPaths = execResult.artifactPaths,
                                                    previewVideoPath = execResult.previewVideoPath,
                                                    costDeltaCny = execResult.costDeltaCny,
                                                    finishedAtMs = finishedAt
                                                )
                                            }
                                        }
                                        msg.copy(
                                            toolInvocations = nextInvocations,
                                            previewVideoPath = execResult.previewVideoPath ?: msg.previewVideoPath,
                                            artifactPaths = (msg.artifactPaths + execResult.artifactPaths).distinct()
                                        )
                                    }
                                }

                                state.copy(
                                    projectId = boundProjectId,
                                    projectTitle = boundProjectTitle,
                                    messages = nextMessages,
                                    spentCny = (state.spentCny + execResult.costDeltaCny).coerceAtLeast(0.0),
                                    latestPreviewVideoPath = execResult.previewVideoPath ?: state.latestPreviewVideoPath,
                                    pendingApproval = approvalReq ?: state.pendingApproval,
                                    activeStatusText = approvalReq?.title ?: execResult.summary,
                                    updatedAtMs = finishedAt
                                )
                            }

                            if (approvalReq != null) {
                                pausedForApproval = approvalReq
                                break
                            }
                        }

                        if (pausedForApproval != null) {
                            updateAndPersist { state ->
                                state.copy(
                                    isRunning = false,
                                    pendingApproval = pausedForApproval,
                                    activeStatusText = pausedForApproval.title,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            }
                            return@launch
                        }
                    }

                    // 达到最大步数保护上限，优雅停机
                    val limitMsg = AgentChatMessage(
                        id = newMessageId(),
                        role = AgentMessageRole.ASSISTANT,
                        content = "已连续自动执行 $maxToolIterations 步工具调用，为防止无限循环已暂时停驻。如需继续推进剩余章节，请回复「继续」。",
                        previewVideoPath = _sessionState.value.latestPreviewVideoPath
                    )
                    updateAndPersist { state ->
                        state.copy(
                            messages = state.messages + limitMsg,
                            isRunning = false,
                            activeStatusText = "已达单轮步数上限",
                            updatedAtMs = System.currentTimeMillis()
                        )
                    }
                }
                activeLoopJob.set(loopJob)
                try {
                    loopJob.join()
                } finally {
                    activeLoopJob.compareAndSet(loopJob, null)
                }
                if (loopJob.isCancelled && _sessionState.value.isRunning) {
                    updateAndPersist { state ->
                        state.copy(
                            isRunning = false,
                            activeStatusText = "已暂停",
                            updatedAtMs = System.currentTimeMillis()
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            withContext(NonCancellable) {
                updateAndPersist { state ->
                    state.copy(
                        isRunning = false,
                        activeStatusText = "已暂停",
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
            }
            throw ce
        } catch (err: Exception) {
            val detail = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
            val errorMsg = AgentChatMessage(
                id = newMessageId(),
                role = AgentMessageRole.ASSISTANT,
                content = "导演 Agent 执行遇到异常：$detail\n你可以检查网络或模型配置后重试。"
            )
            updateAndPersist { state ->
                state.copy(
                    messages = state.messages + errorMsg,
                    isRunning = false,
                    activeStatusText = "执行出错",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    private fun buildLlmConversation(state: AgentSessionState): List<AgentLlmMessage> {
        val result = mutableListOf<AgentLlmMessage>()
        result.add(
            AgentLlmMessage(
                role = "system",
                content = buildSystemPrompt(state)
            )
        )
        for (msg in state.messages) {
            when (msg.role) {
                AgentMessageRole.USER -> {
                    result.add(AgentLlmMessage(role = "user", content = msg.content))
                }
                AgentMessageRole.SYSTEM -> {
                    result.add(AgentLlmMessage(role = "user", content = "[系统通知] ${msg.content}"))
                }
                AgentMessageRole.ASSISTANT -> {
                    if (msg.toolInvocations.isEmpty()) {
                        result.add(AgentLlmMessage(role = "assistant", content = msg.content))
                    } else {
                        result.add(
                            AgentLlmMessage(
                                role = "assistant",
                                content = msg.content.ifBlank { null },
                                toolCalls = msg.toolInvocations.map { inv ->
                                    AgentLlmToolCall(
                                        id = inv.id,
                                        name = inv.toolName,
                                        argumentsJson = inv.argumentsJson
                                    )
                                }
                            )
                        )
                        msg.toolInvocations.forEach { inv ->
                            val toolBody = inv.payloadJson.ifBlank { inv.summary.ifBlank { "{}" } }
                            result.add(
                                AgentLlmMessage(
                                    role = "tool",
                                    toolCallId = inv.id,
                                    name = inv.toolName,
                                    content = toolBody
                                )
                            )
                        }
                    }
                }
            }
        }
        return result
    }

    internal fun buildSystemPrompt(state: AgentSessionState): String = buildString {
        appendLine("你是长篇小说影视化全自动总控导演 Agent，负责将用户的原著小说制作成高品质 16:9 真人电影级长视频。")
        appendLine()
        appendLine("【铁律与创作标准】")
        appendLine("1. 100% 忠实原著：严格还原小说原文的人物性格、核心情节、对白与氛围，绝不魔改、绝不套用爽文短剧/狗血反转/标题党套路。")
        appendLine("2. 16:9 真人写实电影感：所有画面提示词、定妆照、关键帧与镜头语言必须坚持 16:9 电影级真人写实摄影质感，拒绝竖屏土味短剧风。")
        appendLine("3. 绝不截断章节：导入或读取小说时必须完整保留全部章节内容。")
        appendLine("4. 强制忠实度闭环：每次调用 adapt_chapter_storyboard 改编完章节分镜后，必须紧接着调用 check_and_repair_fidelity 核验并自动修复遗漏的原著对白与漏绑角色。")
        appendLine("5. 全自动端到端推进：除以下两种审批门控外，不要停下来反复询问用户，请自动串联全部工具直至合成章节 MP4 或长篇总电影：")
        appendLine("   - 门控 A：调用 generate_character_portraits 后，若工具返回等待角色定妆审批（CHARACTER_PORTRAITS），系统会自动暂停；用户确认通过后继续，若用户给出修改意见则立即按反馈重绘定妆照。")
        appendLine("   - 门控 B：调用 generate_chapter_videos 时，若预计费用触发预算上限（BUDGET_LIMIT），系统会自动暂停；用户批准后以 bypass_budget_pause=true 继续渲染。")
        appendLine("6. 推荐使用标准流水线：import_novel_text -> build_story_bible -> generate_character_portraits -> (用户确认定妆) -> adapt_chapter_storyboard -> check_and_repair_fidelity -> generate_chapter_keyframes -> (可选 inspect_visual_consistency) -> generate_chapter_videos -> generate_chapter_voiceover -> compose_chapter_video -> (多章时 merge_long_film)。")
        appendLine()
        appendLine("【当前会话上下文】")
        appendLine("- session_id: ${state.sessionId}")
        if (state.projectId.isNotBlank()) {
            appendLine("- active_project_id: ${state.projectId}")
            appendLine("- active_project_title: ${state.projectTitle}")
        } else {
            appendLine("- active_project_id: (尚未绑定，请先导入小说或查询已有项目)")
        }
        appendLine("- 当前已累计花费: ¥${String.format(java.util.Locale.ROOT, "%.2f", state.spentCny)}")
        appendLine("- 预算上限: ¥${String.format(java.util.Locale.ROOT, "%.2f", state.approvalPolicy.budgetCapCny)}")
    }

    private fun buildApprovalDecisionPrompt(
        request: AgentApprovalRequest,
        approved: Boolean,
        feedback: String
    ): String = when (request.kind) {
        ApprovalKind.CHARACTER_PORTRAITS -> {
            if (approved) {
                buildString {
                    append("我已确认角色定妆照通过。")
                    if (feedback.isNotEmpty()) append("补充意见：$feedback。")
                    append("请立即继续自动推进后续流程：改编章节分镜、核验修复原著忠实度、生成首帧、渲染视频、合成配音并输出章节电影 MP4。")
                }
            } else {
                buildString {
                    append("角色定妆照未通过审核，需要重新生成。")
                    if (feedback.isNotEmpty()) {
                        append("我的修改意见：$feedback。")
                    }
                    append("请根据以上意见立即重新调用 generate_character_portraits 更新并重绘角色定妆照。")
                }
            }
        }
        ApprovalKind.BUDGET_LIMIT -> {
            if (approved) {
                buildString {
                    append("我已批准本次预算放行。")
                    if (feedback.isNotEmpty()) append("备注：$feedback。")
                    append("请立即以 bypass_budget_pause=true 继续调用 generate_chapter_videos 完成视频渲染，并继续配音与章节成片合成。")
                }
            } else {
                buildString {
                    append("我拒绝了本次超预算渲染。")
                    if (feedback.isNotEmpty()) append("原因：$feedback。")
                    append("请停止高费用视频渲染，简要汇报当前进度即可。")
                }
            }
        }
        ApprovalKind.STORYBOARD_REVIEW -> {
            if (approved) {
                buildString {
                    append("分镜脚本已确认通过。")
                    if (feedback.isNotEmpty()) append("补充意见：$feedback。")
                    append("请继续核验忠实度并推进首帧、视频、配音与成片合成。")
                }
            } else {
                buildString {
                    append("分镜脚本需要修改。")
                    if (feedback.isNotEmpty()) append("修改意见：$feedback。")
                    append("请按要求重新改编分镜。")
                }
            }
        }
    }

    private fun updateInvocationStatusInMessages(
        messages: List<AgentChatMessage>,
        invocationId: String,
        newStatus: ToolCallStatus,
        note: String
    ): List<AgentChatMessage> {
        if (invocationId.isBlank()) return messages
        return messages.map { msg ->
            if (msg.toolInvocations.none { it.id == invocationId }) {
                msg
            } else {
                msg.copy(
                    toolInvocations = msg.toolInvocations.map { inv ->
                        if (inv.id != invocationId) {
                            inv
                        } else {
                            inv.copy(
                                status = newStatus,
                                summary = if (inv.summary.isBlank()) note else "${inv.summary}（$note）"
                            )
                        }
                    }
                )
            }
        }
    }

    private fun extractProjectBindingFromPayload(
        payloadJson: String,
        fallbackId: String,
        fallbackTitle: String
    ): Pair<String, String> {
        if (payloadJson.isBlank()) return fallbackId to fallbackTitle
        val obj = runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrNull()
            ?: return fallbackId to fallbackTitle
        val id = obj["project_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { fallbackId }
        val title = obj["project_title"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.ifBlank { obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }
            .orEmpty()
            .ifBlank { fallbackTitle }
        return id to title
    }

    private fun updateStatusOnly(statusText: String) {
        _sessionState.value = _sessionState.value.copy(activeStatusText = statusText)
    }

    private fun updateToolInvocation(
        messageId: String,
        invocationId: String,
        transform: (AgentToolInvocation) -> AgentToolInvocation
    ) {
        val current = _sessionState.value
        val updatedMessages = current.messages.map { msg ->
            if (msg.id != messageId) {
                msg
            } else {
                msg.copy(
                    toolInvocations = msg.toolInvocations.map { inv ->
                        if (inv.id == invocationId) transform(inv) else inv
                    }
                )
            }
        }
        _sessionState.value = current.copy(messages = updatedMessages)
    }

    private suspend fun updateAndPersist(
        transform: (AgentSessionState) -> AgentSessionState
    ): AgentSessionState {
        val updated = transform(_sessionState.value)
        _sessionState.value = updated
        withContext(ioDispatcher) {
            sessionStore.saveSession(updated)
        }
        return updated
    }

    private fun newSessionId(): String = "sess_${UUID.randomUUID().toString().take(12)}"
    private fun newMessageId(): String = "msg_${UUID.randomUUID().toString().take(10)}"
}
