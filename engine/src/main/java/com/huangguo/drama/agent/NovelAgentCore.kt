package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.data.projectBudgetUsageCny
import com.huangguo.drama.data.remote.BudgetExceededException
import com.huangguo.drama.data.withModelCallBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import com.huangguo.drama.data.CorruptedProjectLifecycleException
import com.huangguo.drama.data.isProjectTrashed
import com.huangguo.drama.domain.ParsedNovelBook
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import okio.ByteString.Companion.encodeUtf8
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * 长篇小说影视化自主导演 Agent 核心（ReAct 工具编排循环 + 内核级审批令牌 + 连续失败熔断 + 消息队列 + 每步会话落盘）。
 */
class NovelAgentCore(
    private val modelSlotStore: AgentModelSlotStore,
    private val sessionStore: AgentSessionStore,
    private val llmBackend: AgentLlmBackend,
    private val toolExecutor: NovelToolExecutor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxToolIterations: Int = 32,
    initialSession: AgentSessionState? = null,
    private val skillCatalogProvider: (() -> String)? = null,
    private val contextCompactor: ((List<AgentChatMessage>, String) -> List<AgentChatMessage>)? = null,
    private val budgetRepository: DramaRepository? = null
) {
    private class PauseRequestedException : CancellationException("用户手动暂停了导演 Agent")
    private class DirectorApprovalRequired(val spent: Double) : Exception()

    private data class QueuedUserMessage(
        val text: String,
        val attachedNovelTitle: String?,
        val attachedNovelText: String?,
        val attachedBook: ParsedNovelBook?,
        val targetSessionId: String,
        val targetProjectId: String,
        val targetEpoch: Long
    )

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
    private val runMutex = Mutex()
    private val persistMutex = Mutex()
    private val controlLock = Any()
    private val runGeneration = AtomicLong(0L)
    // Reloading an identical session can leave sessionState unchanged. UI work still expires.
    private val sessionEpoch = MutableStateFlow(0L)
    val sessionEpochState = sessionEpoch.asStateFlow()
    private var activeLoopJob: Job? = null
    private var queueOwner: Any? = null
    private var pendingSessionChanges = 0
    private val pendingMessageQueue = ArrayDeque<QueuedUserMessage>()
    private val sessionTemporaryBudgetCaps = ConcurrentHashMap<String, Double>()
    private val pausePersistScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private fun effectiveApprovalPolicy(
        sessionId: String,
        basePolicy: AgentApprovalPolicy
    ): AgentApprovalPolicy {
        val sanitized = basePolicy.sanitized()
        if (!sanitized.pauseOnBudgetLimit) return sanitized
        val tempCap = sessionTemporaryBudgetCaps[sessionId]?.takeIf { it.isFinite() && it > 0.0 } ?: return sanitized
        return sanitized.copy(budgetCapCny = maxOf(sanitized.budgetCapCny, tempCap))
    }

    val currentSessionEpoch: Long get() = sessionEpoch.value

    fun isSessionReady(epoch: Long): Boolean = synchronized(controlLock) {
        pendingSessionChanges == 0 && currentSessionEpoch == epoch
    }

    fun captureMessageTarget(): Triple<String, String, Long> = synchronized(controlLock) {
        val state = _sessionState.value
        Triple(state.sessionId, state.projectId, currentSessionEpoch)
    }

    /** Announce the transition before waiting for the run lock. Do not silently eat sends
     * while the old conversation is still on screen, including during cold restoration. */
    private suspend fun <T> changingSession(pause: Boolean = true, block: suspend () -> T): T {
        synchronized(controlLock) { pendingSessionChanges++ }
        try {
            if (pause) pauseRun()
            return runMutex.withLock { block() }
        } finally {
            synchronized(controlLock) { pendingSessionChanges-- }
        }
    }

    private val _queuedMessageCount = MutableStateFlow(0)
    val queuedMessageCount: StateFlow<Int> = _queuedMessageCount.asStateFlow()

    // 仅由本次审批恢复的循环持有，完成、暂停、异常或进入下一个审批时自动失效。
    private class ApprovalGrant(
        var portraitProject: String? = null,
        var portraitVersion: String? = null,
        var comicScope: String? = null,
        var budgetScope: String? = null,
        var budgetTool: String? = null,
        var budgetEstimatedCostCny: Double? = null,
    )

    private val _sessionState = MutableStateFlow(
        initialSession?.sanitizedCosts() ?: AgentSessionState(
            sessionId = newSessionId(),
            approvalPolicy = modelSlotStore.approvalPolicyState.value
        )
    )
    val sessionState: StateFlow<AgentSessionState> = _sessionState.asStateFlow()
    private val bootstrapSessionId = _sessionState.value.sessionId.takeIf { initialSession == null }

    /**
     * 冷启动会话恢复：优先加载最近一个带有待审批请求的会话，否则加载最近活跃会话，
     * 并将异常残留的 RUNNING / PENDING 工具调用收敛为 FAILED。
     */
    suspend fun restoreLatestSessionIfAvailable(expectedSessionId: String? = bootstrapSessionId): Boolean {
        return changingSession(pause = false) {
            val placeholder = _sessionState.value
            if (expectedSessionId != bootstrapSessionId || placeholder.sessionId != bootstrapSessionId ||
                placeholder.messages.isNotEmpty() || placeholder.isRunning || placeholder.pendingApproval != null) {
                return@changingSession false
            }
            val summaries = sessionHistory("")
            if (summaries.isEmpty()) return@changingSession false
            val target = summaries.firstOrNull { it.hasPendingApproval } ?: summaries.first()
            val loaded = withContext(ioDispatcher) { sessionStore.loadSession(target.sessionId) }
                ?: return@changingSession false

            val converged = convergeDanglingInvocations(
                state = loaded.copy(
                    isRunning = false,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value
                ),
                reason = "cancelled"
            )
            activate(converged)
            if (converged != loaded) {
                persistCurrentState()
            }
            true
        }
    }

    suspend fun sendUserMessage(
        text: String,
        attachedNovelTitle: String? = null,
        attachedNovelText: String? = null,
        attachedBook: ParsedNovelBook? = null,
        expectedSessionId: String? = null,
        expectedProjectId: String? = null,
        expectedSessionEpoch: Long? = null,
        onQueued: () -> Unit = {}
    ) {
        val cleanText = text.trim()
        val cleanNovel = attachedNovelText?.trim().orEmpty()
        if (cleanText.isEmpty() && cleanNovel.isEmpty()) return

        val owner = Any()
        val drain = synchronized(controlLock) {
            val active = _sessionState.value
            check(pendingSessionChanges == 0) { "会话正在切换，未发送，请稍后重试" }
            if ((expectedSessionId != null && active.sessionId != expectedSessionId) ||
                (expectedSessionEpoch != null && currentSessionEpoch != expectedSessionEpoch) ||
                (expectedProjectId != null && active.projectId != expectedProjectId)
            ) {
                throw IllegalStateException("会话或项目已切换，请在新会话中重新发送")
            }
            pendingMessageQueue.addLast(
                QueuedUserMessage(
                    text = cleanText,
                    attachedNovelTitle = attachedNovelTitle,
                    attachedNovelText = cleanNovel.ifEmpty { null },
                    attachedBook = attachedBook,
                    targetSessionId = active.sessionId,
                    targetProjectId = active.projectId,
                    targetEpoch = currentSessionEpoch
                )
            )
            _queuedMessageCount.value = pendingMessageQueue.size
            if (queueOwner == null) queueOwner = owner
            queueOwner === owner
        }
        try {
            onQueued()
            if (drain) runMutex.withLock { processUserMessageQueueLocked(owner) }
        } finally {
            releaseQueue(owner)
        }
    }

    private fun releaseQueue(owner: Any) = synchronized(controlLock) {
        // Normal drains release ownership together with the empty check. An aborted drain
        // must discard its own remaining messages before a new sender can take over.
        if (queueOwner === owner) {
            pendingMessageQueue.clear()
            _queuedMessageCount.value = 0
            queueOwner = null
        }
    }

    private fun shouldContinueMessageQueue(owner: Any): Boolean = synchronized(controlLock) {
        when {
            queueOwner !== owner -> false
            pendingMessageQueue.isNotEmpty() -> true
            else -> {
                // Release ownership atomically with the empty check so a concurrent sender
                // cannot enqueue work after the check and leave it stranded.
                queueOwner = null
                false
            }
        }
    }

    fun clearQueuedMessages() {
        synchronized(controlLock) {
            pendingMessageQueue.clear()
            _queuedMessageCount.value = 0
        }
    }

    private suspend fun processUserMessageQueueLocked(owner: Any) {
        while (true) {
            val (item, runGen) = synchronized(controlLock) {
                if (queueOwner !== owner) return
                // 判空与释放必须原子化，否则此处入队的消息会无人处理。
                if (pendingMessageQueue.isEmpty()) {
                    queueOwner = null
                    return
                }
                val next = pendingMessageQueue.removeFirst()
                _queuedMessageCount.value = pendingMessageQueue.size
                val activeState = _sessionState.value
                if (activeState.sessionId != next.targetSessionId ||
                    activeState.projectId != next.targetProjectId ||
                    currentSessionEpoch != next.targetEpoch
                ) {
                    return@synchronized next to -1L
                }
                next to runGeneration.incrementAndGet()
            }
            if (runGen < 0L) {
                if (shouldContinueMessageQueue(owner)) continue
                return
            }

            val currentSessionId = item.targetSessionId
            val cleanText = item.text.trim()
            val cleanNovel = item.attachedNovelText?.trim().orEmpty()
            val titleLabel = item.attachedNovelTitle?.trim().orEmpty().ifBlank { "未命名小说" }
            var savedNovelPath: String? = null

            val composedUserContent = buildString {
                if (cleanText.isNotEmpty()) {
                    append(cleanText)
                }
                if (cleanNovel.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    if (item.attachedBook != null || cleanNovel.length > LARGE_NOVEL_INLINE_THRESHOLD) {
                        val file = withContext(ioDispatcher + NonCancellable) {
                            sessionStore.saveAttachedNovelText(
                                sessionId = currentSessionId,
                                title = titleLabel,
                                novelText = cleanNovel,
                                book = item.attachedBook
                            )
                        }
                        savedNovelPath = file.absolutePath
                        append("【已附带完整原著小说文件：《$titleLabel》（共 ${cleanNovel.length} 字，已安全缓存至本地工作区，请直接调用 import_novel_text 导入全书）】\n")
                        append("开头节选：")
                        append(AgentContextCompactor.safeHeadSlice(cleanNovel, LARGE_NOVEL_PREVIEW_CHARS))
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

            // 新指令取代未决审批。
            val snapshotBeforeSend = _sessionState.value
            val hasStaleApproval = snapshotBeforeSend.pendingApproval != null ||
                snapshotBeforeSend.messages.any { msg ->
                    msg.toolInvocations.any { it.status == ToolCallStatus.WAITING_APPROVAL }
                }
            val now = System.currentTimeMillis()
            try {
                currentCoroutineContext().ensureActive()
                updateAndPersistForGeneration(runGen) { current ->
                check(current.sessionId == item.targetSessionId && current.projectId == item.targetProjectId) {
                    "会话或项目已切换，已取消写入原消息"
                }
                val cleanedMessages = if (hasStaleApproval) {
                    convergeWaitingApprovalInvocations(current.messages, now)
                } else {
                    current.messages
                }
                current.copy(
                    projectTitle = current.projectTitle.ifBlank { item.attachedNovelTitle?.trim().orEmpty() },
                    messages = cleanedMessages + userMessage,
                    pendingApproval = null,
                    attachedNovelFilePath = if (cleanNovel.isEmpty()) current.attachedNovelFilePath else savedNovelPath,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value,
                    updatedAtMs = now
                )
                }
            } finally {
                val path = savedNovelPath
                if (path != null && _sessionState.value.attachedNovelFilePath != path) {
                    withContext(NonCancellable) { sessionStore.discardUnreferencedAttachment(path) }
                }
            }

            if (!isGenerationActive(runGen)) return

            if (!ensureDirectorConfiguredOrGuideUser()) {
                if (shouldContinueMessageQueue(owner)) continue
                return
            }

            if (!isGenerationActive(runGen)) return

            if (!executeAgentLoopLocked(runGen)) {
                if (shouldContinueMessageQueue(owner)) continue
                return
            }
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
     * 原子化更新审批策略并响应审批请求，避免策略保存与恢复执行之间的并发竞态。
     */
    suspend fun updatePolicyAndRespondApproval(
        newPolicy: AgentApprovalPolicy,
        approvalId: String,
        approved: Boolean,
        feedback: String = ""
    ) {
        val safePolicy = newPolicy.sanitized()
        runMutex.withLock {
            if (_sessionState.value.pendingApproval?.id != approvalId) return@withLock
            modelSlotStore.saveApprovalPolicy(safePolicy)
            updateAndPersist { current ->
                current.copy(
                    approvalPolicy = modelSlotStore.approvalPolicyState.value,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            respondToApprovalLocked(
                requestId = approvalId,
                approved = approved,
                userFeedback = feedback,
                policyUpdated = true
            )
        }
    }

    private suspend fun respondToApprovalLocked(
        requestId: String,
        approved: Boolean,
        userFeedback: String,
        policyUpdated: Boolean = false
    ) {
        val cleanFeedback = userFeedback.trim()
        val current = _sessionState.value
        val pending = current.pendingApproval
        if (pending == null || pending.id != requestId) {
            return
        }

        val owner = Any()
        val runGen = synchronized(controlLock) {
            queueOwner = owner
            runGeneration.incrementAndGet()
        }
        try {
            resumeApprovalLocked(runGen, current, pending, approved, cleanFeedback, owner, policyUpdated)
        } finally {
            releaseQueue(owner)
        }
    }

    private suspend fun resumeApprovalLocked(
        runGen: Long,
        current: AgentSessionState,
        pending: AgentApprovalRequest,
        approved: Boolean,
        cleanFeedback: String,
        owner: Any,
        policyUpdated: Boolean
    ) {
        val raisedBudget = approved && policyUpdated && pending.kind == ApprovalKind.BUDGET_LIMIT
        val resume = current.messages.flatMap { it.toolInvocations }.singleOrNull {
            approved && it.id == pending.toolInvocationId && it.status == ToolCallStatus.WAITING_APPROVAL &&
                it.toolName in NovelAgentComicTools.TOOL_NAMES
        }
        val nextInvocationStatus = when {
            !approved -> ToolCallStatus.FAILED
            resume != null -> ToolCallStatus.PENDING
            else -> ToolCallStatus.SUCCEEDED
        }
        val updatedMessages = updateInvocationStatusInMessages(
            messages = current.messages,
            invocationId = pending.toolInvocationId,
            newStatus = nextInvocationStatus,
            note = if (approved) {
                "用户已批准${if (cleanFeedback.isNotEmpty()) "（备注：$cleanFeedback）" else ""}"
            } else {
                "用户未通过${if (cleanFeedback.isNotEmpty()) "（反馈：$cleanFeedback）" else ""}"
            }
        )
        val decisionPrompt = if (resume != null) {
            "我已确认本次漫画操作。系统会按原参数执行，请核对工具结果，禁止重复提交。$cleanFeedback"
        } else if (raisedBudget) {
            "我已调整预算，请按新额度重新检查后继续。${cleanFeedback}"
        } else buildApprovalDecisionPrompt(
            request = pending,
            approved = approved,
            feedback = cleanFeedback
        )
        val userDecisionMsg = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.USER,
            content = decisionPrompt
        )

        val version: String? = null
        updateAndPersistForGeneration(runGen) { state ->
            state.copy(
                messages = updatedMessages + userDecisionMsg,
                pendingApproval = null,
                approvalPolicy = modelSlotStore.approvalPolicyState.value,
                activeStatusText = if (approved) "已收到确认，正在继续执行..." else "已收到修改意见，正在重新处理...",
                updatedAtMs = System.currentTimeMillis()
            )
        }

        // Rejecting a budget request always stops locally, independent of UI text.
        if (!approved && pending.kind in setOf(ApprovalKind.BUDGET_LIMIT, ApprovalKind.COMIC_MUTATION)) {
            clearQueuedMessages()
            updateAndPersistForGeneration(runGen) { state ->
                state.copy(
                    isRunning = false,
                    activeStatusText = if (pending.kind == ApprovalKind.COMIC_MUTATION) "已取消漫画操作" else "已暂停执行（预算审批）",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            return
        }

        if (!isGenerationActive(runGen)) return

        if (!ensureDirectorConfiguredOrGuideUser()) {
            return
        }

        if (!isGenerationActive(runGen)) return

        val grant = if (approved) approvalGrant(pending, current) else ApprovalGrant()
        if (raisedBudget) {
            grant.budgetScope = null
            grant.budgetTool = null
            grant.budgetEstimatedCostCny = null
        }
        executeAgentLoopLocked(runGen, grant, resume)
        processUserMessageQueueLocked(owner)
    }

    fun pauseRun() {
        val (jobToCancel, pausedGen, pausedSessionId, pausedEpoch) = synchronized(controlLock) {
            val nextGen = runGeneration.incrementAndGet()
            queueOwner = null
            pendingMessageQueue.clear()
            _queuedMessageCount.value = 0
            val current = activeLoopJob
            activeLoopJob = null
            val state = _sessionState.value
            listOf(current, nextGen, state.sessionId, sessionEpoch.value)
        }
        (jobToCancel as? Job)?.cancel(PauseRequestedException())
        val targetGen = pausedGen as Long
        val targetSessionId = pausedSessionId as String
        val targetEpoch = pausedEpoch as Long
        var shouldPersist = false
        _sessionState.update { current ->
            if (!current.isRunning) {
                current
            } else {
                shouldPersist = true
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
        if (shouldPersist) {
            pausePersistScope.launch {
                runMutex.withLock {
                    if (sessionEpoch.value == targetEpoch &&
                        runGeneration.get() == targetGen &&
                        _sessionState.value.sessionId == targetSessionId &&
                        !_sessionState.value.isRunning
                    ) {
                        persistCurrentState()
                    }
                }
            }
        }
    }

    /** Never apply a captured policy or chat after a later restore, edit or switch. */
    suspend fun observeApprovalPolicy() {
        modelSlotStore.approvalPolicyState.collect {
            _sessionState.update { current ->
                val latest = modelSlotStore.approvalPolicyState.value
                if (current.approvalPolicy == latest) current else current.copy(approvalPolicy = latest)
            }
        }
    }

    private fun activate(state: AgentSessionState) {
        synchronized(controlLock) {
            sessionEpoch.value += 1L
            pendingMessageQueue.clear()
            _queuedMessageCount.value = 0
            _sessionState.update { state.copy(approvalPolicy = modelSlotStore.approvalPolicyState.value) }
        }
    }

    suspend fun updateApprovalPolicy(policy: AgentApprovalPolicy) {
        val safePolicy = policy.sanitized()
        runMutex.withLock {
            modelSlotStore.saveApprovalPolicy(safePolicy)
            updateAndPersist { current ->
                current.copy(
                    approvalPolicy = modelSlotStore.approvalPolicyState.value,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
    }

    /**
     * 供前端一键压缩当前会话上下文（空闲时可用）。
     * 优先使用外部注入的 [contextCompactor]，未注入时回退到内置按轮次边界折叠摘要。
     */
    suspend fun compactContextNow(): Boolean {
        return runMutex.withLock {
            val current = _sessionState.value
            if (current.isRunning || current.messages.isEmpty() || current.pendingApproval != null ||
                current.messages.any { msg -> msg.toolInvocations.any { it.status == ToolCallStatus.WAITING_APPROVAL } }) {
                return@withLock false
            }
            val contextHint = current.projectTitle.ifBlank { current.sessionId }
            val compacted = if (contextCompactor != null) {
                try {
                    contextCompactor.invoke(current.messages, contextHint)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    return@withLock false
                }
            } else {
                compactMessagesFallback(current.messages)
            }

            val preserved = preserveSignedTurns(current.messages, compacted)
            if (preserved.isEmpty() || preserved == current.messages) {
                return@withLock false
            }

            updateAndPersist { state ->
                state.copy(
                    messages = preserved,
                    activeStatusText = "已压缩会话上下文（${state.messages.size} → ${preserved.size} 条）",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            true
        }
    }

    suspend fun sessionHistory(query: String): List<AgentSessionSummary> =
        sessionStore.listSessionSummaries(query).filterNot { summary ->
            if (summary.projectId.isBlank()) {
                false
            } else {
                try {
                    budgetRepository?.isProjectTrashed(summary.projectId) == true
                } catch (_: CorruptedProjectLifecycleException) {
                    true
                }
            }
        }

    suspend fun deleteSessions(ids: List<String>) {
        changingSession(pause = _sessionState.value.sessionId in ids) {
            val deleted = sessionStore.deleteSessions(ids)
            if (_sessionState.value.sessionId in deleted) {
                activate(AgentSessionState(newSessionId()))
            }
            check(deleted.containsAll(ids)) { "部分会话删除失败，请刷新后重试" }
        }
    }

    suspend fun switchProjectSession(projectId: String, title: String) {
        changingSession {
            if (budgetRepository?.isProjectTrashed(projectId) == true) return@changingSession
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
            activate(next)
            persistCurrentState()
        }
    }

    suspend fun loadSession(sessionId: String): Boolean {
        return changingSession {
            val loaded = sessionStore.loadSession(sessionId) ?: return@changingSession false
            if (loaded.projectId.isNotBlank() && budgetRepository?.isProjectTrashed(loaded.projectId) == true) return@changingSession false
            val normalized = convergeDanglingInvocations(
                state = loaded.copy(
                    isRunning = false,
                    approvalPolicy = modelSlotStore.approvalPolicyState.value
                ),
                reason = "cancelled"
            )
            activate(normalized)
            true
        }
    }

    suspend fun createNewSession(
        projectId: String = "",
        projectTitle: String = ""
    ): AgentSessionState {
        return changingSession {
            val created = AgentSessionState(
                sessionId = newSessionId(),
                projectId = projectId.trim(),
                projectTitle = projectTitle.trim(),
                approvalPolicy = modelSlotStore.approvalPolicyState.value
            )
            activate(created)
            persistCurrentState()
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
                append("配置完成后，再发送指令即可一键全自动完成原著导入、故事圣经、定妆照审批、忠实分镜改编与漫画分格绘制与排版导出。")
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

    private suspend fun executeAgentLoopLocked(
        runGen: Long, grant: ApprovalGrant = ApprovalGrant(), resume: AgentToolInvocation? = null
    ): Boolean {
        val directorPair = modelSlotStore.resolveProfileWithApiKey(AgentModelSlot.DIRECTOR) ?: return false
        val (directorProfile, directorApiKey) = directorPair
        val toolSpecs = toolExecutor.toolSpecs()
        val displayTitleByTool = toolSpecs.associate { it.name to it.displayTitle }

        if (!isGenerationActive(runGen)) {
            return false
        }

        updateAndPersistForGeneration(runGen) { state ->
            state.copy(
                isRunning = true,
                activeStatusText = "总控导演思考规划中...",
                updatedAtMs = System.currentTimeMillis()
            )
        }

        var loopWasCancelled = false
        val completedNormally = AtomicBoolean(false)
        val externalCancellation = AtomicReference<CancellationException?>(null)

        try {
            coroutineScope {
                val loopJob = launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    var consecutiveFailures = 0
                    var lastFailureDetail = ""
                    val claimedComicVersions = mutableSetOf<String>()
                    val resumedTargets = mutableSetOf<String>()
                    val usedToolCallIds = _sessionState.value.messages
                        .flatMap { it.toolInvocations }
                        .map { it.id }
                        .toMutableSet()

                    try {
                        for (iteration in 0 until maxToolIterations) {
                            currentCoroutineContext().ensureActive()
                            if (!isGenerationActive(runGen)) return@launch

                            val current = _sessionState.value
                            val project = budgetRepository?.let { repo ->
                                current.projectId.takeIf { it.isNotBlank() }?.let { id ->
                                    check(!repo.isProjectTrashed(id)) { "项目已移入回收站，请恢复后再继续" }
                                    repo.observeProject(id).first()
                                }
                            }
                            val snapshot = current.copy(
                                projectAspectRatio = project?.aspectRatio ?: current.projectAspectRatio,
                                approvalPolicy = effectiveApprovalPolicy(current.sessionId, modelSlotStore.approvalPolicyState.value)
                            )
                            val resumed = resume?.takeIf { iteration == 0 }
                            val llmMessages = if (resumed == null) buildLlmConversation(snapshot) else emptyList()
                            updateStatusOnlyForGeneration(runGen, "总控导演正在规划第 ${iteration + 1} 步...")

                            val repo = budgetRepository
                            val estimate = estimateModelRequestCny(llmMessages.sumOf { msg ->
                                msg.requestChars()
                            } + toolSpecs.sumOf { it.description.length + it.parametersSchemaJson.length })
                            val turnResult = if (resumed != null) {
                                // Resume the exact paused invocation before attempting another billable planning turn.
                                AgentLlmTurnResult("", toolCalls = listOf(AgentLlmToolCall(resumed.id, resumed.toolName, resumed.argumentsJson)))
                            } else try {
                                val plan: suspend () -> AgentLlmTurnResult = {
                                    llmBackend.completeWithTools(directorProfile, directorApiKey, llmMessages, toolSpecs)
                                }
                                if (repo == null) plan() else repo.withModelCallBudget(
                                    snapshot.projectId, estimate, "DIRECTOR", directorProfile.modelName,
                                    beforeReserve = {
                                        val spent = maxOf(snapshot.spentCny, repo.projectBudgetUsageCny(snapshot.projectId))
                                        if (RepositoryNovelToolExecutor.shouldTriggerBudgetGate(snapshot.approvalPolicy, spent, estimate)) {
                                            throw DirectorApprovalRequired(spent)
                                        }
                                    },
                                    request = plan
                                )
                            } catch (err: DirectorApprovalRequired) {
                                val requestedAllowance = maxOf(estimate, 200.0)
                                val approval = AgentApprovalRequest(
                                    id = newMessageId(), kind = ApprovalKind.BUDGET_LIMIT,
                                    title = "导演规划需要预算审批",
                                    description = "${snapshot.approvalPolicy.budgetApprovalLabel()}。下一次导演请求预计 ¥${String.format(Locale.ROOT, "%.2f", estimate)}，请调整额度后继续。",
                                    currentSpentCny = err.spent, estimatedCostCny = estimate,
                                    budgetCapCny = snapshot.approvalPolicy.budgetCapCny,
                                    metadataJson = buildJsonObject {
                                        put("project_id", snapshot.projectId)
                                        put("tool_name", "director_plan")
                                        put("current_spent_cny", err.spent)
                                        put("budget_cap_cny", snapshot.approvalPolicy.budgetCapCny)
                                        put("estimated_cost_cny", estimate)
                                        put("requested_allowance_cny", requestedAllowance)
                                    }.toString()
                                )
                                updateAndPersistForGeneration(runGen) { state ->
                                    state.copy(isRunning = false, pendingApproval = approval,
                                        activeStatusText = approval.title, updatedAtMs = System.currentTimeMillis())
                                }
                                return@launch
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: BudgetExceededException) {
                                throw err
                            } catch (err: NonRetryableHttpException) {
                                throw err
                            } catch (err: AgentTransportExhaustedException) {
                                throw err
                            } catch (err: CorruptedProjectLifecycleException) {
                                throw err
                            } catch (err: SecurityException) {
                                throw err
                            } catch (err: Exception) {
                                consecutiveFailures++
                                lastFailureDetail = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                                if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                                    tripCircuitBreaker(
                                        runGen = runGen,
                                        failureCount = consecutiveFailures,
                                        lastError = lastFailureDetail
                                    )
                                    return@launch
                                }
                                updateStatusOnlyForGeneration(
                                    runGen,
                                    "模型调用异常（第 $consecutiveFailures/$MAX_CONSECUTIVE_FAILURES 次），正在重试..."
                                )
                                continue
                            }

                            if (resumed == null && repo != null) {
                                updateAndPersistForGeneration(runGen) { state ->
                                    state.copy(spentCny = (state.spentCny + estimate).coerceAtMost(Double.MAX_VALUE))
                                }
                            }

                            currentCoroutineContext().ensureActive()
                            if (!isGenerationActive(runGen)) return@launch

                            turnResult.incompleteReason()?.let { error("$it，请检查模型配置后继续") }
                            if (turnResult.toolCalls.isEmpty()) {
                                val finalAssistantMsg = AgentChatMessage(
                                    id = newMessageId(),
                                    role = AgentMessageRole.ASSISTANT,
                                    content = turnResult.content,
                                    reasoningContent = turnResult.reasoningContent,
                                )
                                updateAndPersistForGeneration(runGen) { state ->
                                    state.copy(
                                        messages = state.messages + finalAssistantMsg,
                                        isRunning = false,
                                        activeStatusText = "已完成",
                                        updatedAtMs = System.currentTimeMillis()
                                    )
                                }
                                completedNormally.set(true)
                                return@launch
                            }

                            val normalizedToolCalls = if (resumed != null) turnResult.toolCalls else
                                deduplicateToolCalls(turnResult.toolCalls, usedToolCallIds, turnResult.nativeReplay != null)
                            // Leave room for call IDs, signed blocks and the JSON envelope of each result.
                            val callChars = AgentLlmMessage("assistant", turnResult.content,
                                toolCalls = normalizedToolCalls, nativeReplay = turnResult.nativeReplay).requestChars()
                            val systemChars = llmMessages.firstOrNull()?.requestChars() ?: buildSystemPrompt(snapshot).length
                            val available = CompactionConfig().maxTotalChars - systemChars - callChars - 2_000
                            val resultHeaders = normalizedToolCalls.sumOf { it.id.length + it.name.length + 4 }
                            val perResult = (available - resultHeaders) / normalizedToolCalls.size
                            // Refuse an unrepresentable new turn before any tool can write or spend money.
                            // Existing approvals still execute the exact invocation saved by older versions.
                            check(resumed != null || perResult >= 1_088) {
                                "本轮工具参数或签名超过上下文容量，尚未执行工具。请减少单轮调用或改用原著附件。"
                            }
                            val pageBudget = minOf(32_000 / normalizedToolCalls.size, perResult - 1_024).coerceAtLeast(64)
                            val paidInTurn = mutableSetOf<Pair<String, Any>>()
                            val successfulImports = mutableMapOf<List<String>, AgentToolExecutionResult>()
                            val targetsInTurn = mutableSetOf<String>()
                            normalizedToolCalls.forEach { usedToolCallIds.add(it.id) }

                            val assistantMessageId = if (resumed == null) newMessageId() else current.messages.single { message ->
                                message.toolInvocations.any { it.id == resumed.id }
                            }.id
                            val initialInvocations = normalizedToolCalls.map { call ->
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
                                nativeReplay = turnResult.nativeReplay,
                                toolInvocations = initialInvocations
                            )

                            if (resumed == null) updateAndPersistForGeneration(runGen) { state ->
                                state.copy(
                                    messages = state.messages + assistantStepMessage,
                                    updatedAtMs = System.currentTimeMillis()
                                )
                            }

                            var pausedForApproval: AgentApprovalRequest? = null

                            for (call in normalizedToolCalls) {
                                currentCoroutineContext().ensureActive()
                                if (!isGenerationActive(runGen)) return@launch

                                val toolDisplay = displayTitleByTool[call.name] ?: call.name
                                val startedAt = System.currentTimeMillis()

                                updateToolInvocationForGeneration(runGen, assistantMessageId, call.id) { inv ->
                                    inv.copy(status = ToolCallStatus.RUNNING, startedAtMs = startedAt)
                                }
                                updateStatusOnlyForGeneration(runGen, "正在执行：$toolDisplay...")

                                val currentState = _sessionState.value
                                val execResult = try {
                                    val importKey = if (call.name == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT)
                                        importIdentity(call.argumentsJson, snapshot) else null
                                    if (call.name in NovelAgentComicTools.PAID_TOOLS) {
                                        val args = runCatching { json.parseToJsonElement(call.argumentsJson) }.getOrNull()
                                        check(paidInTurn.add(call.name to (args ?: call.argumentsJson.trim()))) { "同轮重复漫画付费请求已阻止" }
                                    }
                                    importKey?.let { successfulImports[it] } ?: toolExecutor.execute(
                                        toolName = call.name,
                                        argsJson = call.argumentsJson,
                                        context = ToolExecutionContext(
                                            sessionId = currentState.sessionId,
                                            projectId = currentState.projectId,
                                            pageBudgetChars = pageBudget,
                                            approvalPolicy = effectiveApprovalPolicy(currentState.sessionId, modelSlotStore.approvalPolicyState.value),
                                            spentCny = currentState.spentCny,
                                            approvedPortraitProjectId = grant.portraitProject,
                                            approvedPortraitVersion = grant.portraitVersion,
                                            approvedComicScope = grant.comicScope,
                                            onConsumeComicApproval = { grant.comicScope = null },
                                            onOperationSettled = { operation, delta ->
                                                recordOperationCost(currentState.sessionId, operation, delta, call.id)
                                            },
                                            claimComicOperation = claimedComicVersions::add,
                                            claimComicTarget = { target ->
                                                if (resumed != null) resumedTargets.add(target)
                                                else target !in resumedTargets && targetsInTurn.add(target)
                                            },
                                            isCurrentProject = {
                                                isGenerationActive(runGen) && _sessionState.value.let {
                                                    it.sessionId == currentState.sessionId && it.projectId == currentState.projectId
                                                }
                                            },
                                            approvedBudgetEpisodeId = grant.budgetScope,
                                            approvedBudgetToolName = grant.budgetTool,
                                            approvedBudgetEstimatedCostCny = grant.budgetEstimatedCostCny,
                                            approvedStoryboards = currentState.approvedStoryboards,
                                            attachedNovelFilePath = currentState.attachedNovelFilePath,
                                            attachedNovelTitle = currentState.projectTitle,
                                            onConsumePortraitApproval = {
                                                grant.portraitProject = null
                                                grant.portraitVersion = null
                                            },
                                            onConsumeBudgetApproval = {
                                                grant.budgetScope = null
                                                grant.budgetTool = null
                                                grant.budgetEstimatedCostCny = null
                                            },
                                            onStatusUpdate = { status -> updateStatusOnlyForGeneration(runGen, status) }
                                        )
                                    ).also { result ->
                                        if (importKey != null && result.ok && result.approvalRequest == null) {
                                            successfulImports[importKey] = result.copy(costDeltaCny = 0.0, operationId = null)
                                        }
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (stop: BudgetExceededException) {
                                    throw stop
                                } catch (err: NonRetryableHttpException) {
                                    throw err
                                } catch (err: Exception) {
                                    val detail = err.message.orEmpty().ifBlank { err.javaClass.simpleName }
                                    AgentToolExecutionResult(
                                        ok = false,
                                        summary = "执行 ${call.name} 失败：$detail",
                                        payloadJson = buildJsonObject { put("error", detail) }.toString()
                                    )
                                }

                                if (!isGenerationActive(runGen)) return@launch

                                val finishedAt = System.currentTimeMillis()
                                val delta = execResult.costDeltaCny.safeCny()
                                val approvalReq = execResult.approvalRequest?.sanitized()?.copy(toolInvocationId = call.id)
                                val newStatus = when {
                                    approvalReq != null -> ToolCallStatus.WAITING_APPROVAL
                                    execResult.ok -> ToolCallStatus.SUCCEEDED
                                    else -> ToolCallStatus.FAILED
                                }

                                if (approvalReq == null) {
                                    if (execResult.ok) {
                                        consecutiveFailures = 0
                                        lastFailureDetail = ""
                                    } else {
                                        consecutiveFailures++
                                        lastFailureDetail = execResult.summary.ifBlank { "工具 ${call.name} 执行失败" }
                                    }
                                }
                                val shouldTripBreaker = approvalReq == null &&
                                    !execResult.ok &&
                                    (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES ||
                                        call.name == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT)

                                val importedNovelSucceeded =
                                    call.name == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT &&
                                        execResult.ok && approvalReq == null
                                val (boundProjectId, boundProjectTitle) = extractProjectBindingFromPayload(
                                    payloadJson = if (importedNovelSucceeded) execResult.payloadJson else "",
                                    fallbackId = currentState.projectId,
                                    fallbackTitle = currentState.projectTitle
                                )

                                updateAndPersistForGeneration(runGen) { state ->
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
                                                        costDeltaCny = if (execResult.operationId in state.settledOperationIds) inv.costDeltaCny else delta,
                                                        finishedAtMs = finishedAt
                                                    )
                                                    approvalReq != null && inv.status == ToolCallStatus.PENDING -> inv.copy(
                                                        status = ToolCallStatus.FAILED,
                                                        summary = "因前置步骤等待审批已跳过",
                                                        payloadJson = SKIPPED_PAUSED_FOR_APPROVAL_JSON,
                                                        finishedAtMs = finishedAt
                                                    )
                                                    shouldTripBreaker && inv.status == ToolCallStatus.PENDING -> inv.copy(
                                                        status = ToolCallStatus.FAILED,
                                                        summary = "因连续失败触发熔断已跳过",
                                                        payloadJson = SKIPPED_CIRCUIT_BREAKER_JSON,
                                                        finishedAtMs = finishedAt
                                                    )
                                                    else -> inv
                                                }
                                            }
                                            msg.copy(
                                                toolInvocations = nextInvocations,
                                                artifactPaths = (msg.artifactPaths + execResult.artifactPaths).distinct()
                                            )
                                        }
                                    }

                                    state.copy(
                                        projectId = boundProjectId,
                                        projectTitle = boundProjectTitle,
                                        approvedStoryboards = if (boundProjectId == state.projectId) state.approvedStoryboards else emptyMap(),
                                        messages = nextMessages,
                                        spentCny = if (execResult.operationId in state.settledOperationIds) state.spentCny
                                            else (state.spentCny + delta).coerceAtMost(Double.MAX_VALUE),
                                        pendingApproval = approvalReq ?: state.pendingApproval,
                                        attachedNovelFilePath = if (importedNovelSucceeded) null else state.attachedNovelFilePath,
                                        activeStatusText = approvalReq?.title ?: execResult.summary,
                                        updatedAtMs = finishedAt
                                    )
                                }

                                if (approvalReq != null) {
                                    pausedForApproval = approvalReq
                                    break
                                }

                                if (shouldTripBreaker) {
                                    tripCircuitBreaker(
                                        runGen = runGen,
                                        failureCount = consecutiveFailures,
                                        lastError = lastFailureDetail
                                    )
                                    return@launch
                                }
                            }

                            if (pausedForApproval != null) {
                                updateAndPersistForGeneration(runGen) { state ->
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
                        )
                        updateAndPersistForGeneration(runGen) { state ->
                            state.copy(
                                messages = state.messages + limitMsg,
                                isRunning = false,
                                activeStatusText = "已达单轮步数上限",
                                updatedAtMs = System.currentTimeMillis()
                            )
                        }
                    } catch (ce: CancellationException) {
                        if (ce !is PauseRequestedException && isGenerationActive(runGen)) {
                            externalCancellation.compareAndSet(null, ce)
                        }
                        throw ce
                    }
                }

                val registered = synchronized(controlLock) {
                    if (runGeneration.get() != runGen) {
                        false
                    } else {
                        activeLoopJob = loopJob
                        true
                    }
                }
                if (!registered) {
                    loopJob.cancel(PauseRequestedException())
                    loopWasCancelled = true
                    return@coroutineScope
                }

                loopJob.start()
                try {
                    loopJob.join()
                } finally {
                    synchronized(controlLock) {
                        if (activeLoopJob === loopJob) {
                            activeLoopJob = null
                        }
                    }
                    if (loopJob.isCancelled) {
                        loopWasCancelled = true
                    }
                }
            }
            externalCancellation.get()?.let { throw it }
        } catch (ce: CancellationException) {
            loopWasCancelled = true
            throw ce
        } catch (err: Exception) {
            clearQueuedMessages()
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
        return completedNormally.get()
    }

    private suspend fun tripCircuitBreaker(
        runGen: Long,
        failureCount: Int,
        lastError: String
    ) {
        clearQueuedMessages()
        val detail = lastError.ifBlank { "未知执行错误" }
        val breakerMsg = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.ASSISTANT,
            content = buildString {
                appendLine("连续 $failureCount 次模型或工具调用全部失败，已触发自动熔断停止执行，避免无效消耗 Token。")
                appendLine("最近一次错误：$detail")
                append("修复建议：请检查模型设置与 API Key、网络连通性或目标章节/项目状态，修正后再回复「继续」。")
            },
        )
        updateAndPersistForGeneration(runGen) { state ->
            convergeDanglingInvocations(
                state = state.copy(
                    messages = state.messages + breakerMsg,
                    isRunning = false,
                    activeStatusText = "连续失败已熔断",
                    updatedAtMs = System.currentTimeMillis()
                ),
                reason = "circuit_breaker"
            )
        }
    }

    private fun importIdentity(arguments: String, snapshot: AgentSessionState): List<String>? {
        val args = runCatching { Json.parseToJsonElement(arguments) as? JsonObject }.getOrNull() ?: return null
        val attached = snapshot.attachedNovelFilePath?.takeIf(String::isNotBlank)
        val source = if (attached != null) "attachment:$attached" else args.str("novel_text").encodeUtf8().sha256().hex()
        return listOf(args.str("project_id").trim(), source, args.str("title").trim().ifBlank { snapshot.projectTitle },
            args.str("visual_style").trim().ifBlank { RepositoryNovelToolExecutor.DEFAULT_CINEMA_VISUAL_STYLE })
    }

    fun deduplicateToolCalls(
        toolCalls: List<AgentLlmToolCall>,
        existingIds: Set<String> = emptySet(),
        preserveNativeOrder: Boolean = false
    ): List<AgentLlmToolCall> {
        val seen = HashSet<String>(existingIds)
        val distinct = if (preserveNativeOrder) toolCalls else toolCalls.distinctBy { call ->
            val args = runCatching { json.parseToJsonElement(call.argumentsJson) }.getOrNull()
            Triple(if (call.name in NovelAgentComicTools.PAID_TOOLS) "" else call.id.trim(), call.name, args ?: call.argumentsJson.trim())
        }
        return distinct.mapIndexed { index, call ->
            val baseId = call.id.trim().ifBlank { "call_${index + 1}" }
            val uniqueId = if (seen.add(baseId)) {
                baseId
            } else {
                var suffix = 2
                var candidate = "${baseId}_dup$suffix"
                while (!seen.add(candidate)) {
                    suffix++
                    candidate = "${baseId}_dup$suffix"
                }
                candidate
            }
            if (uniqueId == call.id) call else call.copy(id = uniqueId)
        }
    }

    private fun preserveSignedTurns(original: List<AgentChatMessage>, compacted: List<AgentChatMessage>): List<AgentChatMessage> {
        val end = original.indexOfLast { it.role == AgentMessageRole.ASSISTANT }
        val signed = original.filter { it.nativeReplay != null }.associateBy { it.id }
        val recentStart = (original.size - RECENT_FULL_MESSAGES_WINDOW).coerceAtLeast(0)
        val anchor = if (end >= 0 && original[end].toolInvocations.isNotEmpty()) minOf(end, recentStart) else recentStart
        // Keep messages inside RECENT_FULL_MESSAGES_WINDOW (and the latest tool turn) intact,
        // including freshly read source and skill text, without truncating them during compaction.
        val tail = original.drop(anchor)
        val ids = tail.mapTo(hashSetOf()) { it.id }
        return compacted.filterNot { it.id in ids }.map { signed[it.id] ?: it } + tail
    }

    private fun AgentLlmMessage.requestChars(): Int = content.orEmpty().length + role.length +
        toolCallId.orEmpty().length + name.orEmpty().length + toolCalls.sumOf { it.argumentsJson.length + it.id.length + it.name.length } +
        (nativeReplay?.blocks?.sumOf { it.toString().length } ?: 0)

    fun buildLlmConversation(state: AgentSessionState): List<AgentLlmMessage> {
        val effectiveMessages = contextCompactor?.let { compactor ->
            val contextHint = state.projectTitle.ifBlank { state.sessionId }
            val compacted = safeRunCatching { compactor(state.messages, contextHint) }.getOrNull()
            if (compacted != null && (compacted.isNotEmpty() || state.messages.isEmpty())) {
                preserveSignedTurns(state.messages, compacted)
            } else {
                state.messages
            }
        } ?: state.messages

        val result = mutableListOf<AgentLlmMessage>()
        result.add(
            AgentLlmMessage(
                role = "system",
                content = buildSystemPrompt(state)
            )
        )
        for (msg in effectiveMessages) {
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
                                nativeReplay = msg.nativeReplay,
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

        // Keep fresh reads intact. A saved approval from an older version may contain an
        // entire manuscript in its arguments; after execution replay a receipt in that case,
        // never a modified signed call or an orphaned tool response.
        val latest = result.indexOfLast { it.role == "assistant" }
        if (latest > 0 && result[latest].toolCalls.isNotEmpty() && result.last().role == "user" &&
            result.first().requestChars() + result.drop(latest).sumOf { it.requestChars() } > CompactionConfig().maxTotalChars) {
            val turn = effectiveMessages.last { it.role == AgentMessageRole.ASSISTANT }
            val receipt = turn.toolInvocations.joinToString("\n") { "${it.toolName}：${it.status} ${it.summary}" }
            result.subList(latest, latest + 1 + turn.toolInvocations.size).clear()
            result.add(latest, AgentLlmMessage("assistant", "工具执行记录（请勿重复提交）：\n" +
                AgentContextCompactor.safeHeadSlice(receipt, MAX_OLD_TOOL_PAYLOAD_CHARS)))
        }
        val lastTurn = latest.takeIf { it > 0 && result[it].toolCalls.isNotEmpty() } ?: result.lastIndex.coerceAtLeast(1)
        val recentCutoffIndex = minOf(lastTurn, (result.size - RECENT_FULL_MESSAGES_WINDOW).coerceAtLeast(1))
        for (idx in 1 until recentCutoffIndex) {
            val msg = result[idx]
            if (msg.role == "tool") {
                val content = msg.content.orEmpty()
                if (content.length > MAX_OLD_TOOL_PAYLOAD_CHARS) {
                    result[idx] = msg.copy(
                        content = AgentContextCompactor.compactJson(content, MAX_OLD_TOOL_PAYLOAD_CHARS)
                    )
                }
            }
        }
        var chars = result.sumOf { it.requestChars() }
        val limit = CompactionConfig().maxTotalChars
        var first = 1
        while (chars > limit && first < lastTurn) {
            chars -= result[first++].requestChars()
            while (first < lastTurn && result[first].role == "tool") chars -= result[first++].requestChars()
        }
        check(chars <= limit) { "最近工具结果超过上下文容量，请分段读取或另开会话" }
        if (first > 1) result.subList(1, first).clear()
        return result
    }

    fun buildSystemPrompt(state: AgentSessionState): String = buildString {
        appendLine("你是长篇小说影视化全自动总控导演 Agent，负责将用户的原著小说制作成高品质 ${state.projectAspectRatio} 忠实原著的 AI 漫画作品。")
        appendLine()
        appendLine("【铁律与创作标准】")
        appendLine("1. 100% 忠实原著：严格还原小说原文的人物性格、核心情节、对白与氛围，绝不魔改、绝不套用爽文短剧/狗血反转/标题党套路。")
        appendLine("2. ${state.projectAspectRatio} 精致国漫/漫画视觉规范：所有画面提示词、角色设定图、关键帧与漫画分格必须严格遵循 ${state.projectAspectRatio} 画幅与全书美术圣经。")
        appendLine("3. 绝不截断章节：导入或读取小说时必须完整保留全部章节内容。")
        appendLine("4. 强制忠实度闭环：adapt_comic_chapter（及修订工具 edit_comic_structure）已内置原著忠实度核验与修复；若有未解决对白或结构问题，暂停制作并请用户复核。仅按用户指示重新修复或修订。")
        appendLine("5. 全自动端到端推进：除以下审批门控外，不要停下来反复询问用户，请自动串联全部工具直至完成漫画分格绘制、视觉质检并导出漫画 PDF / CBZ：")
        appendLine("   - 门控 A：调用 generate_character_portraits 后，若工具返回等待角色定妆审批（CHARACTER_PORTRAITS），系统会自动暂停；用户确认通过后继续，若用户给出修改意见则立即按反馈重绘定妆照。")
        appendLine("   - 门控 B：调用付费生图/漫画绘制工具时，若预计费用触发预算上限（BUDGET_LIMIT），系统会自动暂停；用户批准后内核会自动注入一次性放行令牌，你只需直接重新调用对应工具继续执行即可。")
        appendLine("6. 推荐使用标准漫画流水线：import_novel_text -> build_story_bible -> generate_character_portraits -> (用户确认角色定妆) -> adapt_comic_chapter -> render_comic_panels -> inspect_comic_quality -> export_comic_chapter（多章合订时调用 export_comic_omnibus）。")
        val skillCatalog = skillCatalogProvider?.let { provider ->
            safeRunCatching { provider().trim() }.getOrNull()
        }.orEmpty()
        if (skillCatalog.isNotBlank()) {
            appendLine()
            appendLine("【可用技能目录】")
            appendLine(skillCatalog.replace("16:9", state.projectAspectRatio))
            appendLine("技能或历史对话中的旧画幅与当前项目冲突时，始终使用 ${state.projectAspectRatio}。")
        }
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
        appendLine("- 本会话累计估算费用: ¥${String.format(Locale.ROOT, "%.2f", state.spentCny)}")
        appendLine("- ${state.approvalPolicy.budgetApprovalLabel()}；项目和月度硬限额独立生效，不得用会话费用推算项目余额。")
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
                    append("请立即继续自动推进后续流程：改编章节漫画脚本、核验修复原著忠实度、绘制漫画分格、执行视觉质检并导出漫画 PDF / CBZ。")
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
                    append("请立即重新调用被暂停的工具继续完成制作，并继续后续视觉质检与漫画 PDF / CBZ 导出。")
                }
            } else {
                buildString {
                    append("我拒绝了本次超预算执行。")
                    if (feedback.isNotEmpty()) append("原因：$feedback。")
                    append("请停止高费用渲染，简要汇报当前进度即可。")
                }
            }
        }
        ApprovalKind.COMIC_MUTATION -> if (approved) {
            "已确认此漫画版本的操作，请核对结果，禁止重复提交。"
        } else "已拒绝漫画操作，请停止。"
    }

    private fun approvalGrant(
        pending: AgentApprovalRequest,
        state: AgentSessionState
    ): ApprovalGrant {
        val meta = safeRunCatching { json.parseToJsonElement(pending.metadataJson).jsonObject }.getOrNull()
        fun scope(key: String) = (meta?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeUnless { it.isEmpty() || it == "*" }
        return when (pending.kind) {
            ApprovalKind.CHARACTER_PORTRAITS -> ApprovalGrant(
                portraitProject = scope("project_id")?.takeIf { scope("portrait_version") != null },
                portraitVersion = scope("portrait_version")
            )
            ApprovalKind.BUDGET_LIMIT -> {
                val metaSpent = (meta?.get("current_spent_cny") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it >= 0.0 } ?: pending.currentSpentCny
                val metaCap = (meta?.get("budget_cap_cny") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it >= 0.0 } ?: pending.budgetCapCny
                val metaAllowance = (meta?.get("requested_allowance_cny") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it > 0.0 }
                val amount = (meta?.get("estimated_cost_cny") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() && it > 0.0 } ?: pending.estimatedCostCny
                val effectiveAllowance = metaAllowance ?: maxOf(amount, 200.0)
                val temporarySessionCap = maxOf(
                    metaCap,
                    state.approvalPolicy.budgetCapCny,
                    metaSpent + amount,
                    metaSpent + effectiveAllowance
                )
                if (temporarySessionCap.isFinite() && temporarySessionCap > 0.0) {
                    sessionTemporaryBudgetCaps.merge(state.sessionId, temporarySessionCap) { old, new -> maxOf(old, new) }
                }
                val tool = scope("tool_name") ?: state.messages.asSequence().flatMap { it.toolInvocations.asSequence() }
                    .firstOrNull { it.id == pending.toolInvocationId }?.toolName?.takeIf { it.isNotBlank() }
                val scopeId = scope("episode_id") ?: scope("project_id")
                if (tool == null || tool == "director_plan" || scopeId == null || !amount.isFinite() || amount <= 0.0 ||
                    kotlin.math.abs(amount - pending.estimatedCostCny) > 0.000001
                ) ApprovalGrant()
                else ApprovalGrant(
                    comicScope = scope("comic_scope"),
                    budgetScope = scopeId,
                    budgetTool = tool,
                    budgetEstimatedCostCny = amount
                )
            }
            ApprovalKind.COMIC_MUTATION -> ApprovalGrant(comicScope = scope("comic_scope"))
        }
    }

    private fun convergeWaitingApprovalInvocations(
        messages: List<AgentChatMessage>,
        now: Long
    ): List<AgentChatMessage> {
        return messages.map { msg ->
            if (msg.toolInvocations.none { it.status == ToolCallStatus.WAITING_APPROVAL }) {
                msg
            } else {
                msg.copy(
                    toolInvocations = msg.toolInvocations.map { inv ->
                        if (inv.status == ToolCallStatus.WAITING_APPROVAL) {
                            inv.copy(
                                status = ToolCallStatus.FAILED,
                                summary = if (inv.summary.isBlank()) {
                                    "审批已跳过（用户发送了新消息）"
                                } else {
                                    "${inv.summary}（审批已跳过：用户发送了新消息）"
                                },
                                payloadJson = inv.payloadJson.ifBlank { SKIPPED_APPROVAL_SUPERSEDED_JSON },
                                finishedAtMs = now
                            )
                        } else {
                            inv
                        }
                    }
                )
            }
        }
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

    private fun compactMessagesFallback(messages: List<AgentChatMessage>): List<AgentChatMessage> {
        if (messages.size <= RECENT_FULL_MESSAGES_WINDOW) return messages
        val splitIdx = messages.size - RECENT_FULL_MESSAGES_WINDOW
        val older = messages.subList(0, splitIdx)
        val recent = messages.subList(splitIdx, messages.size)
        val summaryBody = buildString {
            appendLine("已自动压缩较早的 ${older.size} 条历史对话摘要：")
            older.forEachIndexed { idx, msg ->
                val roleLabel = when (msg.role) {
                    AgentMessageRole.USER -> "用户"
                    AgentMessageRole.ASSISTANT -> "导演"
                    AgentMessageRole.SYSTEM -> "系统"
                }
                val textPreview = msg.content.trim().replace(Regex("\\s+"), " ").take(80)
                val toolsSummary = if (msg.toolInvocations.isNotEmpty()) {
                    msg.toolInvocations.joinToString(", ") { "${it.toolName}:${it.status.name}" }
                } else {
                    ""
                }
                append("- #${idx + 1}[$roleLabel] ")
                if (textPreview.isNotEmpty()) append(textPreview)
                if (toolsSummary.isNotEmpty()) {
                    if (textPreview.isNotEmpty()) append(" | ")
                    append("工具: $toolsSummary")
                }
                appendLine()
            }
        }.trim()
        val summaryMsg = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.SYSTEM,
            content = summaryBody
        )
        return listOf(summaryMsg) + recent
    }

    internal fun extractProjectBindingFromPayload(
        payloadJson: String,
        fallbackId: String,
        fallbackTitle: String
    ): Pair<String, String> {
        if (payloadJson.isBlank()) return fallbackId to fallbackTitle
        val obj = safeRunCatching { json.parseToJsonElement(payloadJson).jsonObject }.getOrNull()
            ?: return fallbackId to fallbackTitle
        val id = obj["project_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            .ifBlank { fallbackId }
        if (id == NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) return fallbackId to fallbackTitle
        val explicitProjectTitle = obj["project_title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val isEpisodeScoped = obj["episode_id"] != null || obj["chapter_number"] != null
        val projectLevelTitle = if (!isEpisodeScoped) {
            obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        } else {
            ""
        }
        val title = explicitProjectTitle
            .ifBlank { projectLevelTitle }
            .ifBlank { if (id == fallbackId) fallbackTitle else "" }
        return id to title
    }

    private fun isGenerationActive(expectedGen: Long): Boolean =
        runGeneration.get() == expectedGen

    private fun updateStatusOnlyForGeneration(expectedGen: Long, statusText: String) {
        _sessionState.update { current ->
            if (!isGenerationActive(expectedGen)) current else current.copy(activeStatusText = statusText)
        }
    }

    private fun updateToolInvocationForGeneration(
        expectedGen: Long,
        messageId: String,
        invocationId: String,
        transform: (AgentToolInvocation) -> AgentToolInvocation
    ) {
        _sessionState.update { current ->
            if (!isGenerationActive(expectedGen)) {
                current
            } else {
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
    }

    private suspend fun updateAndPersistForGeneration(
        expectedGen: Long,
        transform: (AgentSessionState) -> AgentSessionState
    ): AgentSessionState {
        var applied = false
        val updated = _sessionState.updateAndGet { current ->
            if (!isGenerationActive(expectedGen)) {
                current
            } else {
                applied = true
                transform(current)
            }
        }
        if (applied) {
            persistCurrentState()
        }
        return updated
    }

    /** A UI operation keeps its input snapshot and approval local to this suspended call. */
    suspend fun runComicUiOperation(
        projectId: String, tool: String, label: String, estimate: Double,
        confirm: suspend (AgentApprovalRequest) -> Boolean,
        execute: suspend () -> com.huangguo.drama.comic.ComicChapter
    ): com.huangguo.drama.comic.ComicChapter {
        val owner = checkNotNull(toolExecutor as? RepositoryNovelToolExecutor)
        val live = checkNotNull(currentCoroutineContext()[ComicCallBudget])
        val session = _sessionState.value.sessionId
        val scope = UUID.randomUUID().toString()
        var output: com.huangguo.drama.comic.ComicChapter? = null
        suspend fun run(approved: Boolean): AgentToolExecutionResult {
            live.verify()
            val context = ToolExecutionContext(session, projectId, modelSlotStore.approvalPolicyState.value,
                _sessionState.value.spentCny, approvedBudgetEpisodeId = scope.takeIf { approved },
                onOperationSettled = { operation, delta -> recordOperationCost(session, operation, delta) },
                approvedBudgetToolName = tool.takeIf { approved }, approvedBudgetEstimatedCostCny = estimate.takeIf { approved })
            return owner.runBudgeted(projectId, scope, tool, label, estimate, context) {
                live.verify()
                output = execute()
                AgentToolExecutionResult(true, label, "{}")
            }
        }
        val initial = run(false)
        val result = initial.approvalRequest?.let { request ->
            if (!confirm(request)) throw CancellationException("已取消漫画付费操作")
            run(true)
        } ?: initial
        if (result.approvalRequest != null) throw BudgetExceededException(result.summary)
        check(result.ok) { result.summary }
        return checkNotNull(output)
    }

    data class ComicBatchBudgetAuth(
        val operationCapCny: Double?,
        val projectCapCny: Double?,
        val approvedByUser: Boolean
    )

    suspend fun requestComicBatchApproval(
        projectId: String,
        label: String,
        estimate: Double,
        confirm: suspend (AgentApprovalRequest) -> Boolean
    ): ComicBatchBudgetAuth {
        val owner = checkNotNull(toolExecutor as? RepositoryNovelToolExecutor)
        val live = checkNotNull(currentCoroutineContext()[ComicCallBudget])
        val session = _sessionState.value.sessionId
        val scope = UUID.randomUUID().toString()
        var capturedAuth: ComicBatchBudgetAuth? = null
        suspend fun runCheck(approved: Boolean): AgentToolExecutionResult {
            live.verify()
            val context = ToolExecutionContext(
                session, projectId, modelSlotStore.approvalPolicyState.value,
                _sessionState.value.spentCny, approvedBudgetEpisodeId = scope.takeIf { approved },
                approvedBudgetToolName = NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS.takeIf { approved },
                approvedBudgetEstimatedCostCny = estimate.takeIf { approved }
            )
            return owner.runBudgeted(
                projectId, scope, NovelAgentComicTools.TOOL_RENDER_COMIC_PANELS, label, estimate, context
            ) {
                val opCosts = currentCoroutineContext()[com.huangguo.drama.data.OperationCosts]
                capturedAuth = ComicBatchBudgetAuth(
                    operationCapCny = opCosts?.maxCostCny,
                    projectCapCny = opCosts?.projectCapCny,
                    // The policy or ledger may have changed while the confirmation was open.
                    approvedByUser = approved && opCosts?.maxCostCny != null && opCosts.projectCapCny == null
                )
                AgentToolExecutionResult(true, label, "{}")
            }
        }
        val initial = runCheck(false)
        val finalResult = initial.approvalRequest?.let { request ->
            if (!confirm(request)) throw CancellationException("已取消后台漫画入队")
            runCheck(true)
        } ?: initial
        if (finalResult.approvalRequest != null) throw BudgetExceededException(finalResult.summary)
        check(finalResult.ok) { finalResult.summary }
        return checkNotNull(capturedAuth) { "未能取得后台漫画预算授权" }
    }

    private suspend fun recordOperationCost(session: String, operation: String, delta: Double, invocation: String? = null) {
        if (delta <= 0.0 || !delta.isFinite()) return
        fun settle(state: AgentSessionState): AgentSessionState {
            if (state.sessionId != session || operation in state.settledOperationIds) return state
            return state.copy(
                spentCny = (state.spentCny + delta).coerceAtMost(Double.MAX_VALUE),
                settledOperationIds = state.settledOperationIds + operation,
                messages = if (invocation == null) state.messages else state.messages.map { msg ->
                    if (msg.toolInvocations.none { it.id == invocation }) msg else msg.copy(
                        toolInvocations = msg.toolInvocations.map { call ->
                            if (call.id != invocation) call else call.copy(costDeltaCny = call.costDeltaCny + delta)
                        }
                    )
                }
            )
        }
        withContext(NonCancellable + ioDispatcher) {
            persistMutex.withLock {
                val current = _sessionState.updateAndGet(::settle)
                if (current.sessionId == session) sessionStore.saveSession(current)
                else sessionStore.loadSession(session)?.let { sessionStore.saveSession(settle(it)) }
            }
        }
    }

    private suspend fun updateAndPersist(
        transform: (AgentSessionState) -> AgentSessionState
    ): AgentSessionState {
        val updated = _sessionState.updateAndGet(transform)
        persistCurrentState()
        return updated
    }

    private suspend fun persistCurrentState() {
        persistMutex.withLock {
            val latest = _sessionState.value
            withContext(ioDispatcher) {
                sessionStore.saveSession(latest)
            }
        }
    }

    private inline fun <T> safeRunCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun newSessionId(): String = "sess_${UUID.randomUUID().toString().take(12)}"
    private fun newMessageId(): String = "msg_${UUID.randomUUID().toString().take(10)}"

    companion object {
        const val SKIPPED_PAUSED_FOR_APPROVAL_JSON = """{"skipped":true,"reason":"paused_for_approval"}"""
        const val SKIPPED_CANCELLED_JSON = """{"skipped":true,"reason":"cancelled"}"""
        const val SKIPPED_CIRCUIT_BREAKER_JSON = """{"skipped":true,"reason":"circuit_breaker"}"""
        const val SKIPPED_APPROVAL_SUPERSEDED_JSON = """{"skipped":true,"reason":"approval_superseded_by_user_message"}"""
        const val MAX_CONSECUTIVE_FAILURES = 4
        private const val SKIPPED_FALLBACK_JSON = """{"skipped":true}"""
        private const val LARGE_NOVEL_INLINE_THRESHOLD = 2_000
        private const val LARGE_NOVEL_PREVIEW_CHARS = 300
        private const val RECENT_FULL_MESSAGES_WINDOW = 6
        private const val MAX_OLD_TOOL_PAYLOAD_CHARS = 1_200
    }
}
