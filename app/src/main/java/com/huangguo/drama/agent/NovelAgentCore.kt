package com.huangguo.drama.agent

import com.huangguo.drama.data.local.SecureConfigStore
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * 长篇小说影视化自主导演 Agent 核心（ReAct 工具编排循环 + 内核级审批令牌 + 每步会话落盘）。
 */
class NovelAgentCore(
    private val modelSlotStore: AgentModelSlotStore,
    private val sessionStore: AgentSessionStore,
    private val llmBackend: AgentLlmBackend,
    private val toolExecutor: NovelToolExecutor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxToolIterations: Int = 32,
    initialSession: AgentSessionState? = null,
    private val secureConfigStore: SecureConfigStore? = null
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val runMutex = Mutex()
    private val activeLoopJob = AtomicReference<Job?>(null)

    // 内核层一次性审批放行令牌（由 respondToApproval(approved=true) 注入，工具消费一次后自动失效）
    private val pendingPortraitApprovalProjectId = AtomicReference<String?>(null)
    private val pendingBudgetApprovalEpisodeId = AtomicReference<String?>(null)
    private val pendingBudgetApprovalToolName = AtomicReference<String?>(null)
    private val pendingStoryboardApprovalEpisodeId = AtomicReference<String?>(null)

    private val _sessionState = MutableStateFlow(
        initialSession ?: AgentSessionState(
            sessionId = newSessionId(),
            approvalPolicy = modelSlotStore.loadApprovalPolicy()
        )
    )
    val sessionState: StateFlow<AgentSessionState> = _sessionState.asStateFlow()

    /**
     * 冷启动会话恢复：优先加载最近一个带有待审批请求的会话，否则加载最近活跃会话，
     * 并将异常残留的 RUNNING / PENDING 工具调用收敛为 FAILED。
     */
    suspend fun restoreLatestSessionIfAvailable(): Boolean {
        return runMutex.withLock {
            if (_sessionState.value.messages.isNotEmpty() || _sessionState.value.isRunning) {
                return@withLock false
            }
            val summaries = withContext(ioDispatcher) { sessionStore.listSessions() }
            if (summaries.isEmpty()) return@withLock false
            val target = summaries.firstOrNull { it.hasPendingApproval } ?: summaries.first()
            val loaded = withContext(ioDispatcher) { sessionStore.loadSession(target.sessionId) }
                ?: return@withLock false

            val converged = convergeDanglingInvocations(
                state = loaded.copy(
                    isRunning = false,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value
                ),
                reason = "cancelled"
            )
            _sessionState.value = converged
            if (converged != loaded) {
                withContext(ioDispatcher) {
                    sessionStore.saveSession(converged)
                }
            }
            true
        }
    }

    suspend fun sendUserMessage(
        text: String,
        attachedNovelTitle: String? = null,
        attachedNovelText: String? = null
    ) {
        val cleanText = text.trim()
        val cleanNovel = attachedNovelText?.trim().orEmpty()
        if (cleanText.isEmpty() && cleanNovel.isEmpty()) return
        if (_sessionState.value.isRunning) return

        runMutex.withLock {
            if (_sessionState.value.isRunning) return

            val currentSessionId = _sessionState.value.sessionId
            val titleLabel = attachedNovelTitle?.trim().orEmpty().ifBlank { "未命名小说" }
            var savedNovelPath: String? = null

            val composedUserContent = buildString {
                if (cleanText.isNotEmpty()) {
                    append(cleanText)
                }
                if (cleanNovel.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    if (cleanNovel.length > LARGE_NOVEL_INLINE_THRESHOLD) {
                        val file = withContext(ioDispatcher) {
                            sessionStore.saveAttachedNovelText(
                                sessionId = currentSessionId,
                                title = titleLabel,
                                novelText = cleanNovel
                            )
                        }
                        savedNovelPath = file.absolutePath
                        append("【已附带完整原著小说文件：《$titleLabel》（共 ${cleanNovel.length} 字，已安全缓存至本地工作区，请直接调用 import_novel_text 导入全书）】\n")
                        append("开头节选：")
                        append(cleanNovel.take(LARGE_NOVEL_PREVIEW_CHARS))
                        append("...")
                    } else {
                        append("【已附带完整原著小说：《$titleLabel》（共 ${cleanNovel.length} 字）】\n")
                        append(cleanNovel)
                    }
                }
            }

            val userMessage = AgentChatMessage(
                id = newMessageId(),
                role = AgentMessageRole.USER,
                content = composedUserContent
            )

            updateAndPersist { current ->
                current.copy(
                    projectTitle = current.projectTitle.ifBlank { attachedNovelTitle?.trim().orEmpty() },
                    messages = current.messages + userMessage,
                    pendingApproval = null,
                    attachedNovelFilePath = savedNovelPath ?: current.attachedNovelFilePath,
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
        runMutex.withLock {
            respondToApprovalLocked(
                requestId = requestId,
                approved = approved,
                userFeedback = userFeedback
            )
        }
    }

    /**
     * 原子化更新审批策略（含旧配置同步）并响应审批请求，避免策略保存与恢复执行之间的并发竞态。
     */
    suspend fun updatePolicyAndRespondApproval(
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String = ""
    ) {
        val safePolicy = newPolicy.sanitized()
        runMutex.withLock {
            modelSlotStore.saveApprovalPolicy(safePolicy)
            secureConfigStore?.let { cfg ->
                runCatching { modelSlotStore.syncBackToLegacyConfig(cfg) }
            }
            updateAndPersist { current ->
                current.copy(
                    approvalPolicy = safePolicy,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            respondToApprovalLocked(
                requestId = approvalId,
                approved = approved,
                userFeedback = feedback
            )
        }
    }

    private suspend fun respondToApprovalLocked(
        requestId: String,
        approved: Boolean,
        userFeedback: String
    ) {
        val cleanFeedback = userFeedback.trim()
        val current = _sessionState.value
        val pending = current.pendingApproval
        if (pending == null || pending.id != requestId) {
            return
        }

        if (approved) {
            grantOneTimeApprovalToken(pending, current)
        } else {
            clearApprovalTokenForKind(pending.kind)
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

    fun pauseRun() {
        activeLoopJob.getAndSet(null)?.cancel(CancellationException("用户手动暂停了导演 Agent"))
        _sessionState.update { current ->
            if (!current.isRunning) {
                current
            } else {
                convergeDanglingInvocations(
                    state = current.copy(
                        isRunning = false,
                        activeStatusText = "已暂停执行",
                        updatedAtMs = System.currentTimeMillis()
                    ),
                    reason = "cancelled"
                )
            }
        }
    }

    suspend fun updateApprovalPolicy(policy: AgentApprovalPolicy) {
        val safePolicy = policy.sanitized()
        modelSlotStore.saveApprovalPolicy(safePolicy)
        secureConfigStore?.let { cfg ->
            runCatching { modelSlotStore.syncBackToLegacyConfig(cfg) }
        }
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
            clearAllApprovalTokens()
            val existing = sessionStore.findLatestSessionForProject(projectId)
            val next = existing?.let { loaded ->
                convergeDanglingInvocations(
                    state = loaded.copy(
                        projectTitle = title.ifBlank { loaded.projectTitle },
                        isRunning = false,
                        approvalPolicy = modelSlotStore.approvalPolicyState.value
                    ),
                    reason = "cancelled"
                )
            } ?: AgentSessionState(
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
            clearAllApprovalTokens()
            val loaded = sessionStore.loadSession(sessionId) ?: return@withLock false
            val normalized = convergeDanglingInvocations(
                state = loaded.copy(
                    isRunning = false,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value
                ),
                reason = "cancelled"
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
            clearAllApprovalTokens()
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
        modelSlotStore.awaitBootstrap()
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

        var loopWasCancelled = false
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
                                    approvedPortraitProjectId = pendingPortraitApprovalProjectId.get(),
                                    approvedBudgetEpisodeId = pendingBudgetApprovalEpisodeId.get(),
                                    approvedBudgetToolName = pendingBudgetApprovalToolName.get(),
                                    approvedStoryboardEpisodeId = pendingStoryboardApprovalEpisodeId.get(),
                                    attachedNovelFilePath = currentState.attachedNovelFilePath,
                                    attachedNovelTitle = currentState.projectTitle,
                                    onConsumePortraitApproval = { pendingPortraitApprovalProjectId.set(null) },
                                    onConsumeBudgetApproval = {
                                        pendingBudgetApprovalEpisodeId.set(null)
                                        pendingBudgetApprovalToolName.set(null)
                                    },
                                    onConsumeStoryboardApproval = { pendingStoryboardApprovalEpisodeId.set(null) },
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
                                            when {
                                                inv.id == call.id -> inv.copy(
                                                    status = newStatus,
                                                    summary = execResult.summary,
                                                    payloadJson = execResult.payloadJson,
                                                    artifactPaths = execResult.artifactPaths,
                                                    previewVideoPath = execResult.previewVideoPath,
                                                    costDeltaCny = execResult.costDeltaCny,
                                                    finishedAtMs = finishedAt
                                                )
                                                approvalReq != null && inv.status == ToolCallStatus.PENDING -> inv.copy(
                                                    status = ToolCallStatus.FAILED,
                                                    summary = "因前置步骤等待审批已跳过",
                                                    payloadJson = SKIPPED_PAUSED_FOR_APPROVAL_JSON,
                                                    finishedAtMs = finishedAt
                                                )
                                                else -> inv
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
                    if (loopJob.isCancelled) {
                        loopWasCancelled = true
                    }
                }
            }
        } catch (ce: CancellationException) {
            loopWasCancelled = true
            throw ce
        } catch (err: Exception) {
            val detail = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
            val errorMsg = AgentChatMessage(
                id = newMessageId(),
                role = AgentMessageRole.ASSISTANT,
                content = "导演 Agent 执行遇到异常：$detail\n你可以检查网络或模型配置后重试。"
            )
            updateAndPersist { state ->
                convergeDanglingInvocations(
                    state = state.copy(
                        messages = state.messages + errorMsg,
                        isRunning = false,
                        activeStatusText = "执行出错",
                        updatedAtMs = System.currentTimeMillis()
                    ),
                    reason = "cancelled"
                )
            }
        } finally {
            if (loopWasCancelled) {
                withContext(NonCancellable) {
                    updateAndPersist { state ->
                        convergeDanglingInvocations(
                            state = state.copy(
                                isRunning = false,
                                activeStatusText = if (state.activeStatusText.isBlank() || state.isRunning) {
                                    "已暂停"
                                } else {
                                    state.activeStatusText
                                },
                                updatedAtMs = System.currentTimeMillis()
                            ),
                            reason = "cancelled"
                        )
                    }
                }
            }
        }
    }

    internal fun buildLlmConversation(state: AgentSessionState): List<AgentLlmMessage> {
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
                            val toolBody = inv.payloadJson.ifBlank {
                                inv.summary.ifBlank { SKIPPED_FALLBACK_JSON }
                            }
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

        // 上下文预算保护：对倒数 6 条消息之前的历史 tool 输出进行截断，防止 context_length_exceeded
        val recentCutoffIndex = (result.size - RECENT_FULL_MESSAGES_WINDOW).coerceAtLeast(1)
        for (idx in 1 until recentCutoffIndex) {
            val msg = result[idx]
            if (msg.role == "tool") {
                val content = msg.content.orEmpty()
                if (content.length > MAX_OLD_TOOL_PAYLOAD_CHARS) {
                    result[idx] = msg.copy(
                        content = content.take(MAX_OLD_TOOL_PAYLOAD_CHARS) + "\n...[历史工具输出过长已自动截断]"
                    )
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
        appendLine("5. 全自动端到端推进：除以下审批门控外，不要停下来反复询问用户，请自动串联全部工具直至合成章节 MP4 或长篇总电影：")
        appendLine("   - 门控 A：调用 generate_character_portraits 后，若工具返回等待角色定妆审批（CHARACTER_PORTRAITS），系统会自动暂停；用户确认通过后继续，若用户给出修改意见则立即按反馈重绘定妆照。")
        appendLine("   - 门控 B：调用付费生图/配音/视频工具时，若预计费用触发预算上限（BUDGET_LIMIT），系统会自动暂停；用户批准后内核会自动注入一次性放行令牌，你只需直接重新调用对应工具继续执行即可。")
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
        if (!state.attachedNovelFilePath.isNullOrBlank()) {
            appendLine("- attached_novel_file: 已就绪（调用 import_novel_text 时可直接省略 novel_text，系统将自动无损读取完整原著）")
        }
        appendLine("- 当前已累计花费: ¥${String.format(Locale.ROOT, "%.2f", state.spentCny)}")
        appendLine("- 预算上限: ¥${String.format(Locale.ROOT, "%.2f", state.approvalPolicy.budgetCapCny)}")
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
                    append("我已批准本次预算放行，系统内核已授予一次性预算放行令牌。")
                    if (feedback.isNotEmpty()) append("备注：$feedback。")
                    append("请立即重新调用被暂停的工具继续完成制作，并继续后续配音与章节成片合成。")
                }
            } else {
                buildString {
                    append("我拒绝了本次超预算执行。")
                    if (feedback.isNotEmpty()) append("原因：$feedback。")
                    append("请停止高费用渲染，简要汇报当前进度即可。")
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
                    append("请调用 adapt_chapter_storyboard 并将我的修改意见填入 revision_feedback 参数重新改编分镜。")
                }
            }
        }
    }

    private fun grantOneTimeApprovalToken(
        pending: AgentApprovalRequest,
        state: AgentSessionState
    ) {
        val meta = runCatching { json.parseToJsonElement(pending.metadataJson).jsonObject }.getOrNull()
        val metaProjectId = meta?.get("project_id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val metaEpisodeId = meta?.get("episode_id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val metaToolName = meta?.get("tool_name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

        when (pending.kind) {
            ApprovalKind.CHARACTER_PORTRAITS -> {
                pendingPortraitApprovalProjectId.set(
                    metaProjectId.ifBlank { state.projectId.ifBlank { "*" } }
                )
            }
            ApprovalKind.BUDGET_LIMIT -> {
                pendingBudgetApprovalEpisodeId.set(
                    metaEpisodeId.ifBlank { metaProjectId.ifBlank { "*" } }
                )
                pendingBudgetApprovalToolName.set(metaToolName.ifBlank { null })
            }
            ApprovalKind.STORYBOARD_REVIEW -> {
                pendingStoryboardApprovalEpisodeId.set(metaEpisodeId.ifBlank { "*" })
            }
        }
    }

    private fun clearApprovalTokenForKind(kind: ApprovalKind) {
        when (kind) {
            ApprovalKind.CHARACTER_PORTRAITS -> pendingPortraitApprovalProjectId.set(null)
            ApprovalKind.BUDGET_LIMIT -> {
                pendingBudgetApprovalEpisodeId.set(null)
                pendingBudgetApprovalToolName.set(null)
            }
            ApprovalKind.STORYBOARD_REVIEW -> pendingStoryboardApprovalEpisodeId.set(null)
        }
    }

    private fun clearAllApprovalTokens() {
        pendingPortraitApprovalProjectId.set(null)
        pendingBudgetApprovalEpisodeId.set(null)
        pendingBudgetApprovalToolName.set(null)
        pendingStoryboardApprovalEpisodeId.set(null)
    }

    private fun convergeDanglingInvocations(
        state: AgentSessionState,
        reason: String
    ): AgentSessionState {
        val hasDangling = state.messages.any { msg ->
            msg.toolInvocations.any { it.status == ToolCallStatus.PENDING || it.status == ToolCallStatus.RUNNING }
        }
        if (!hasDangling) return state

        val now = System.currentTimeMillis()
        val skippedPayload = """{"skipped":true,"reason":"$reason"}"""
        val convergedMessages = state.messages.map { msg ->
            if (msg.toolInvocations.none { it.status == ToolCallStatus.PENDING || it.status == ToolCallStatus.RUNNING }) {
                msg
            } else {
                msg.copy(
                    toolInvocations = msg.toolInvocations.map { inv ->
                        if (inv.status == ToolCallStatus.PENDING || inv.status == ToolCallStatus.RUNNING) {
                            inv.copy(
                                status = ToolCallStatus.FAILED,
                                summary = inv.summary.ifBlank { "执行已中断（$reason）" },
                                payloadJson = inv.payloadJson.ifBlank { skippedPayload },
                                finishedAtMs = now
                            )
                        } else {
                            inv
                        }
                    }
                )
            }
        }
        return state.copy(messages = convergedMessages, updatedAtMs = now)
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

    internal fun extractProjectBindingFromPayload(
        payloadJson: String,
        fallbackId: String,
        fallbackTitle: String
    ): Pair<String, String> {
        if (payloadJson.isBlank()) return fallbackId to fallbackTitle
        val obj = runCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrNull()
            ?: return fallbackId to fallbackTitle
        val id = obj["project_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { fallbackId }
        val explicitProjectTitle = obj["project_title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val isEpisodeScoped = obj["episode_id"] != null || obj["chapter_number"] != null
        val projectLevelTitle = if (!isEpisodeScoped) {
            obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        } else {
            ""
        }
        val title = explicitProjectTitle
            .ifBlank { projectLevelTitle }
            .ifBlank { fallbackTitle }
        return id to title
    }

    private fun updateStatusOnly(statusText: String) {
        _sessionState.update { current ->
            current.copy(activeStatusText = statusText)
        }
    }

    private fun updateToolInvocation(
        messageId: String,
        invocationId: String,
        transform: (AgentToolInvocation) -> AgentToolInvocation
    ) {
        _sessionState.update { current ->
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
            current.copy(messages = updatedMessages)
        }
    }

    private suspend fun updateAndPersist(
        transform: (AgentSessionState) -> AgentSessionState
    ): AgentSessionState {
        val updated = _sessionState.updateAndGet(transform)
        withContext(ioDispatcher) {
            sessionStore.saveSession(updated)
        }
        return updated
    }

    private fun newSessionId(): String = "sess_${UUID.randomUUID().toString().take(12)}"
    private fun newMessageId(): String = "msg_${UUID.randomUUID().toString().take(10)}"

    companion object {
        const val SKIPPED_PAUSED_FOR_APPROVAL_JSON = """{"skipped":true,"reason":"paused_for_approval"}"""
        const val SKIPPED_CANCELLED_JSON = """{"skipped":true,"reason":"cancelled"}"""
        private const val SKIPPED_FALLBACK_JSON = """{"skipped":true}"""
        private const val LARGE_NOVEL_INLINE_THRESHOLD = 2_000
        private const val LARGE_NOVEL_PREVIEW_CHARS = 300
        private const val RECENT_FULL_MESSAGES_WINDOW = 6
        private const val MAX_OLD_TOOL_PAYLOAD_CHARS = 1_200
    }
}
