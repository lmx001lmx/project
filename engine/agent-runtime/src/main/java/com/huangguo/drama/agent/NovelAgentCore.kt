package com.huangguo.drama.agent

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.estimateModelRequestCny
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
import kotlinx.coroutines.delay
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
import com.huangguo.drama.domain.model.ComicAspectRatio
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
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
 * 长篇小说漫画化自主导演 Agent 核心（ReAct 工具编排循环 + 内核级审批令牌 + 连续失败熔断 + 消息队列 + 每步会话落盘）。
 */
class NovelAgentCore(
    private val modelSlotStore: AgentModelSlotStore,
    private val sessionStore: AgentSessionStore,
    private val llmBackend: AgentLlmBackend,
    private val toolExecutor: NovelToolExecutor,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxToolIterations: Int = DEFAULT_MAX_TOOL_ITERATIONS,
    initialSession: AgentSessionState? = null,
    private val skillCatalogProvider: (() -> String)? = null,
    private val contextCompactor: ((List<AgentChatMessage>, String) -> List<AgentChatMessage>)? = null,
    private val budgetRepository: DramaRepository? = null,
    private val autoCompactThresholdChars: Int = DEFAULT_AUTO_COMPACT_THRESHOLD_CHARS
) {
    private class PauseRequestedException : CancellationException("用户手动暂停了导演 Agent")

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
    private val pausePersistScope = CoroutineScope(SupervisorJob() + ioDispatcher)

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

    private val _streamingAssistantText = MutableStateFlow("")
    val streamingAssistantText: StateFlow<String> = _streamingAssistantText.asStateFlow()

    private val _sessionTokenUsage = MutableStateFlow(AgentTokenUsage())
    val sessionTokenUsage: StateFlow<AgentTokenUsage> = _sessionTokenUsage.asStateFlow()

    private val _lastTurnTokenUsage = MutableStateFlow<AgentTokenUsage?>(null)
    val lastTurnTokenUsage: StateFlow<AgentTokenUsage?> = _lastTurnTokenUsage.asStateFlow()

    // 仅由本次审批恢复的循环持有，完成、暂停、异常或进入下一个审批时自动失效。
    private class ApprovalGrant(
        var portraitProject: String? = null,
        var portraitVersion: String? = null,
        var comicScope: String? = null,
        var skillScope: String? = null,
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
            val state = _sessionState.value
            val pending = state.pendingApproval ?: return@withLock
            if (pending.id != approvalId) return@withLock
            modelSlotStore.saveApprovalPolicy(safePolicy)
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

        val owner = Any()
        val runGen = synchronized(controlLock) {
            queueOwner = owner
            runGeneration.incrementAndGet()
        }
        try {
            resumeApprovalLocked(runGen, current, pending, approved, cleanFeedback, owner)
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
        owner: Any
    ) {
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

        if (!approved && pending.kind in setOf(ApprovalKind.COMIC_MUTATION, ApprovalKind.SKILL_OVERWRITE)) {
            clearQueuedMessages()
            updateAndPersistForGeneration(runGen) { state ->
                state.copy(
                    isRunning = false,
                    activeStatusText = "已取消操作",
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

        val grant = if (approved) approvalGrant(pending) else ApprovalGrant()
        val completed = executeAgentLoopLocked(runGen, grant, resume)
        if (completed && _sessionState.value.pendingApproval == null) {
            processUserMessageQueueLocked(owner)
        }
    }

    fun pauseRun() {
        val (jobToCancel, pausedGen, pausedSessionId, pausedEpoch) = synchronized(controlLock) {
            val nextGen = runGeneration.incrementAndGet()
            queueOwner = null
            pendingMessageQueue.clear()
            _queuedMessageCount.value = 0
            _streamingAssistantText.value = ""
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
            _streamingAssistantText.value = ""
            _sessionTokenUsage.value = AgentTokenUsage()
            _lastTurnTokenUsage.value = null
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
            val requestMessages = requestContextMessages(current)
            val targetMaxChars = modelSlotStore.resolveProfile(AgentModelSlot.DIRECTOR)
                ?.manualCompactionMaxChars?.takeIf { it > 0 } ?: CompactionConfig().maxTotalChars
            val compacted = compactMessages(requestMessages, contextHint, targetMaxChars)
                ?: return@withLock false
            if (compacted.isEmpty() || compacted == requestMessages) {
                return@withLock false
            }

            updateAndPersist { state ->
                state.copy(
                    compactedContext = AgentContextView(current.sessionId, current.messages.toList(), compacted),
                    activeStatusText = "已压缩请求上下文（${requestMessages.size} → ${compacted.size} 条），完整历史已保留",
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            true
        }
    }

    private fun compactMessages(
        requestMessages: List<AgentChatMessage>,
        contextHint: String,
        targetMaxChars: Int
    ): List<AgentChatMessage>? {
        return try {
            contextCompactor?.invoke(requestMessages, contextHint)
                ?: AgentContextCompactor.compact(
                    messages = requestMessages,
                    projectTitle = contextHint,
                    config = CompactionConfig(maxTotalChars = targetMaxChars)
                ).messages
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun maybeAutoCompactForGeneration(
        runGen: Long,
        snapshot: AgentSessionState
    ): AgentSessionState {
        val threshold = autoCompactThresholdChars
        if (threshold <= 0 || snapshot.messages.isEmpty() || snapshot.pendingApproval != null) return snapshot
        if (snapshot.messages.any { msg -> msg.toolInvocations.any { it.status == ToolCallStatus.WAITING_APPROVAL } }) {
            return snapshot
        }
        val requestMessages = requestContextMessages(snapshot)
        if (AgentContextCompactor.estimateChars(requestMessages) <= threshold) return snapshot
        val contextHint = snapshot.projectTitle.ifBlank { snapshot.sessionId }
        val compacted = compactMessages(requestMessages, contextHint, threshold) ?: return snapshot
        if (compacted.isEmpty() || compacted == requestMessages) return snapshot
        val updated = updateAndPersistForGeneration(runGen) { state ->
            if (state.sessionId != snapshot.sessionId || state.messages != snapshot.messages) {
                state
            } else {
                state.copy(
                    compactedContext = AgentContextView(state.sessionId, state.messages.toList(), compacted),
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        }
        return updated.copy(
            projectTitle = snapshot.projectTitle,
            projectAspectRatio = snapshot.projectAspectRatio,
            approvalPolicy = snapshot.approvalPolicy
        )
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
                    var lastToolTurnSignature: List<Pair<String, String>>? = null
                    var consecutiveIdenticalToolTurns = 0
                    val recentToolTurnSignatures = ArrayDeque<List<Pair<String, String>>>()
                    val claimedComicVersions = mutableSetOf<String>()
                    val resumedTargets = mutableSetOf<String>()
                    val usedToolCallIds = _sessionState.value.messages
                        .flatMap { it.toolInvocations }
                        .map { it.id }
                        .toMutableSet()

                    try {
                        val unlimitedIterations = maxToolIterations <= 0
                        var nextIteration = 0
                        while (unlimitedIterations || nextIteration < maxToolIterations) {
                            val iteration = nextIteration++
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
                                projectTitle = project?.title?.takeIf { it.isNotBlank() } ?: current.projectTitle,
                                projectAspectRatio = project?.aspectRatio ?: current.projectAspectRatio,
                                approvalPolicy = modelSlotStore.approvalPolicyState.value
                            )
                            val resumed = resume?.takeIf { iteration == 0 }
                            val effectiveSnapshot = if (resumed == null) maybeAutoCompactForGeneration(runGen, snapshot) else snapshot
                            if (!isGenerationActive(runGen)) return@launch
                            val llmMessages = if (resumed == null) buildLlmConversation(effectiveSnapshot) else emptyList()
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
                                    val streamBuffer = StringBuilder()
                                    _streamingAssistantText.value = ""
                                    try {
                                        llmBackend.completeWithToolsStreaming(
                                            profile = directorProfile,
                                            apiKey = directorApiKey,
                                            messages = llmMessages,
                                            tools = toolSpecs,
                                            onTextDelta = { delta ->
                                                if (delta.isNotEmpty() && isGenerationActive(runGen)) {
                                                    streamBuffer.append(delta)
                                                    _streamingAssistantText.value = streamBuffer.toString()
                                                }
                                            }
                                        )
                                    } finally {
                                        if (isGenerationActive(runGen)) {
                                            _streamingAssistantText.value = ""
                                        }
                                    }
                                }
                                if (repo == null) plan() else repo.withModelCallBudget(
                                    snapshot.projectId, estimate, "DIRECTOR", directorProfile.modelName,
                                    request = plan
                                )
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
                                val backoffMs = minOf(2_000L, 250L * (1L shl (consecutiveFailures - 1).coerceAtMost(4)))
                                delay(backoffMs)
                                continue
                            }

                            if (resumed == null) {
                                turnResult.usage?.let { turnUsage ->
                                    if (isGenerationActive(runGen)) {
                                        _lastTurnTokenUsage.value = turnUsage
                                        _sessionTokenUsage.update { it + turnUsage }
                                    }
                                }
                            }

                            if (resumed == null && repo != null) {
                                val reconciledCost = reconcileDirectorTurnCostCny(estimate, turnResult.usage)
                                updateAndPersistForGeneration(runGen) { state ->
                                    state.copy(spentCny = (state.spentCny + reconciledCost).coerceAtMost(Double.MAX_VALUE))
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
                            val pageBudget = (32_000 / normalizedToolCalls.size).coerceAtLeast(64)
                            val paidInTurn = mutableSetOf<Pair<String, Any>>()
                            val successfulImports = mutableMapOf<List<String>, AgentToolExecutionResult>()
                            val targetsInTurn = mutableSetOf<String>()
                            normalizedToolCalls.forEach { usedToolCallIds.add(it.id) }

                            val assistantMessageId = if (resumed == null) newMessageId() else current.messages.firstOrNull { message ->
                                message.toolInvocations.any { it.id == resumed.id }
                            }?.id ?: newMessageId()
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

                            val currentTurnSignature = normalizedToolCalls.map { it.name to it.argumentsJson.trim() }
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
                                            approvalPolicy = modelSlotStore.approvalPolicyState.value,
                                            spentCny = currentState.spentCny,
                                            approvedPortraitProjectId = grant.portraitProject,
                                            approvedPortraitVersion = grant.portraitVersion,
                                            approvedComicScope = grant.comicScope,
                                            approvedSkillScope = grant.skillScope,
                                            onConsumeSkillApproval = { grant.skillScope = null },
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
                                            approvedStoryboards = currentState.approvedStoryboards,
                                            attachedNovelFilePath = currentState.attachedNovelFilePath,
                                            attachedNovelTitle = currentState.projectTitle,
                                            onConsumePortraitApproval = {
                                                grant.portraitProject = null
                                                grant.portraitVersion = null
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
                                val bindingFailed = call.name == RepositoryNovelToolExecutor.TOOL_BIND_PROJECT &&
                                    !execResult.ok && approvalReq == null
                                val shouldTripBreaker = approvalReq == null &&
                                    !execResult.ok &&
                                    (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES || bindingFailed ||
                                        call.name == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT)

                                val importedNovelSucceeded =
                                    call.name == RepositoryNovelToolExecutor.TOOL_IMPORT_NOVEL_TEXT &&
                                        execResult.ok && approvalReq == null
                                val explicitlyBoundProject =
                                    call.name == RepositoryNovelToolExecutor.TOOL_BIND_PROJECT &&
                                        execResult.ok && approvalReq == null
                                val (boundProjectId, boundProjectTitle) = extractProjectBindingFromPayload(
                                    payloadJson = if (importedNovelSucceeded || explicitlyBoundProject) execResult.payloadJson else "",
                                    fallbackId = currentState.projectId,
                                    fallbackTitle = currentState.projectTitle
                                )
                                val boundAspectRatio = if (explicitlyBoundProject && boundProjectId.isNotBlank()) {
                                    safeRunCatching {
                                        val obj = json.parseToJsonElement(execResult.payloadJson).jsonObject
                                        val payloadId = obj["project_id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                        if (payloadId != boundProjectId || payloadId == NovelAgentComicTools.DEFAULT_COMIC_PROJECT_ID) {
                                            null
                                        } else {
                                            obj["aspect_ratio"]?.jsonPrimitive?.contentOrNull
                                                ?.takeIf { it.isNotBlank() }
                                                ?.let { ComicAspectRatio.fromRatio(it).ratio }
                                        }
                                    }.getOrNull()
                                } else null
                                if (boundProjectId != currentState.projectId) {
                                    grant.portraitProject = null
                                    grant.portraitVersion = null
                                    grant.comicScope = null
                                    grant.skillScope = null
                                }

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
                                                        summary = if (bindingFailed) "因项目绑定失败已跳过" else "因连续失败触发熔断已跳过",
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
                                        projectAspectRatio = boundAspectRatio ?: state.projectAspectRatio,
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
                                        lastError = lastFailureDetail,
                                        bindingFailed = bindingFailed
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

                            if (resumed == null && currentTurnSignature.isNotEmpty()) {
                                val canonicalSig = canonicalizeTurnSignature(currentTurnSignature)
                                recentToolTurnSignatures.addLast(canonicalSig)
                                while (recentToolTurnSignatures.size > MAX_RECENT_TOOL_SIGNATURES) {
                                    recentToolTurnSignatures.removeFirst()
                                }
                                if (canonicalSig == lastToolTurnSignature) {
                                    consecutiveIdenticalToolTurns++
                                } else {
                                    lastToolTurnSignature = canonicalSig
                                    consecutiveIdenticalToolTurns = 1
                                }
                                val repeatingCycle = detectAlternatingToolCycle(recentToolTurnSignatures)
                                if (consecutiveIdenticalToolTurns >= MAX_CONSECUTIVE_IDENTICAL_TOOL_TURNS || repeatingCycle) {
                                    val reason = if (repeatingCycle) {
                                        "检测到周期性重复调用相同工具循环且无进展，已自动暂停以防死循环"
                                    } else {
                                        "检测到连续 $consecutiveIdenticalToolTurns 轮重复调用相同工具且无进展，已自动暂停以防死循环"
                                    }
                                    tripCircuitBreaker(
                                        runGen = runGen,
                                        failureCount = consecutiveIdenticalToolTurns.coerceAtLeast(MAX_CONSECUTIVE_IDENTICAL_TOOL_TURNS),
                                        lastError = reason
                                    )
                                    return@launch
                                }
                            } else if (resumed == null) {
                                lastToolTurnSignature = null
                                consecutiveIdenticalToolTurns = 0
                                recentToolTurnSignatures.clear()
                            }
                        }

                        // 仅在显式配置了有限步数上限时优雅停机
                        if (!unlimitedIterations) {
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
            updateAndPersistForGeneration(runGen) { state ->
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
                    updateAndPersistForGeneration(runGen) { state ->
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
        lastError: String,
        bindingFailed: Boolean = false
    ) {
        clearQueuedMessages()
        val detail = lastError.ifBlank { "未知执行错误" }
        val breakerMsg = AgentChatMessage(
            id = newMessageId(),
            role = AgentMessageRole.ASSISTANT,
            content = buildString {
                if (bindingFailed) {
                    appendLine("项目绑定失败，已停止本轮后续工具，避免在原项目中误制作。原绑定与已有漫画保持不变。")
                    appendLine("错误：$detail")
                    append("请重新查询并确认目标项目后再绑定；绑定不会迁移或重新生成已有漫画。")
                } else {
                    appendLine("连续 $failureCount 次模型或工具调用全部失败，已触发自动熔断停止执行，避免无效消耗 Token。")
                    appendLine("最近一次错误：$detail")
                    append("修复建议：请检查模型设置与 API Key、网络连通性或目标章节/项目状态，修正后再回复「继续」。")
                }
            },
        )
        updateAndPersistForGeneration(runGen) { state ->
            convergeDanglingInvocations(
                state = state.copy(
                    messages = state.messages + breakerMsg,
                    isRunning = false,
                    activeStatusText = if (bindingFailed) "项目绑定失败，已停止" else "连续失败已熔断",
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
            args.str("visual_style").trim().ifBlank { RepositoryNovelToolExecutor.DEFAULT_COMIC_VISUAL_STYLE })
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

    private fun AgentLlmMessage.requestChars(): Int = content.orEmpty().length + role.length +
        toolCallId.orEmpty().length + name.orEmpty().length + toolCalls.sumOf { it.argumentsJson.length + it.id.length + it.name.length } +
        (nativeReplay?.blocks?.sumOf { it.toString().length } ?: 0)

    private fun requestContextMessages(state: AgentSessionState): List<AgentChatMessage> {
        val manualView = state.compactedContext
        return if (manualView != null && manualView.sessionId == state.sessionId &&
            state.messages.take(manualView.source.size) == manualView.source) {
            manualView.messages + state.messages.drop(manualView.source.size)
        } else {
            state.messages
        }
    }

    fun buildLlmConversation(state: AgentSessionState): List<AgentLlmMessage> {
        val effectiveMessages = requestContextMessages(state)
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

        return result
    }

    fun buildSystemPrompt(state: AgentSessionState): String = buildString {
        appendLine("你是长篇小说漫画化全自动总控导演 Agent，负责将用户的原著小说制作成高品质 ${state.projectAspectRatio} 忠实原著的 AI 漫画作品。")
        appendLine()
        appendLine("【铁律与创作标准】")
        appendLine("1. 100% 忠实原著：严格还原小说原文的人物性格、核心情节、对白与氛围，绝不魔改、绝不套用爽文短剧/狗血反转/标题党套路。")
        appendLine("2. ${state.projectAspectRatio} 精致国漫/漫画视觉规范：所有画面提示词、角色与场景设定图及漫画分格必须严格遵循 ${state.projectAspectRatio} 画幅与全书美术圣经。")
        appendLine("3. 绝不截断章节：导入或读取小说时必须完整保留全部章节内容。")
        appendLine("4. 强制忠实度闭环：adapt_comic_chapter（及修订工具 edit_comic_structure）已内置原著忠实度核验与修复；若有未解决对白或结构问题，暂停制作并请用户复核。仅按用户指示重新修复或修订。")
        appendLine("5. 全自动端到端推进：除以下审批门控外，不要停下来反复询问用户，请自动串联全部工具直至完成漫画分格绘制、视觉质检并导出漫画 PDF / CBZ：")
        appendLine("   - 门控 A：调用 generate_character_portraits 后，若工具返回等待角色定妆审批（CHARACTER_PORTRAITS），系统会自动暂停；用户确认通过后继续，若用户给出修改意见则立即按反馈重绘定妆照。")
        appendLine("   - 费用仅用于统计，无需请求预算审批。覆盖或删除漫画仍需按工具要求确认。")
        appendLine("6. 推荐使用标准漫画流水线：import_novel_text -> build_story_bible -> generate_character_portraits -> (用户确认角色定妆) -> adapt_comic_chapter -> render_comic_panels -> inspect_comic_quality -> export_comic_chapter（多章合订时调用 export_comic_omnibus）。")
        appendLine("   - 局部修复与分格导演：修脸/修眼神/修手/局部瑕疵用付费工具 inpaint_comic_panel（会走预算与防重复提交门控，需目标分格已有底图；勿与 regenerate_comic_panel 整格重绘混用）。批量设置分格 model_override 或导演字段用 edit_comic_structure 的 update_panel_director（支持 panel_ids 或 panel_indexes 批量，参数非法会整批拒绝且不部分写入）。项目级 cloud_safety_tier、harmonize_same_scene_tone 与章节级 warm_glow_strength 只能用 edit_comic_structure 的 update_project_render_policy 修改（update_panel_director 会忽略这些全局参数）。")
        val stepLimitHint = if (maxToolIterations > 0) {
            "达到本轮工具步数上限时，说明已完成与待覆盖的范围，等待用户回复「继续」后再推进。"
        } else {
            ""
        }
        appendLine("7. 工具调用边界：本轮传入的工具定义就是全部可用工具。只能使用其中名字完全匹配的工具；不要调用 ToolSearch、工具搜索、MCP、Task、Agent、subagent 或委派工具，也不要声称已创建子任务。本应用没有工具发现或子 Agent 调度能力。收到 unknown_tool 后，不得再次调用该名称，应改用已提供的合适工具，或直接说明当前缺少对应能力。全书角色与场景提取请直接调用 build_story_bible，并依据 sample_coverage 继续，直到工具结果显示覆盖完整。$stepLimitHint")
        appendLine("8. 项目绑定：除 import_novel_text 明确导入与 bind_project 明确切换外，只要 active_project_id 非空，项目与漫画工具都必须操作该 ID；调用时省略 project_id，绝不要从旧消息或猜测中复制另一个项目 ID。未绑定项目时先用 get_project_status 查询；仅可在用户明确选择项目后用 bind_project 绑定，或对该次只读/改编调用显式传入已确认 ID。漫画工具不访问默认项目。")
        appendLine("9. 批量图片任务使用绘图槽位配置的 maxConcurrency 进行有界并发；只有用户明确要求降低速度或并发时才传入更小的 max_concurrency，不要超过配置上限。单张生图失败时保留成功图片并继续其他排队图片；达到绘图模型设置的连续失败阈值后停止提交新图。费用上限触发后立即停止且不要重试。")
        val skillCatalog = skillCatalogProvider?.let { provider ->
            safeRunCatching { provider().trim() }.getOrNull()
        }.orEmpty()
        if (skillCatalog.isNotBlank()) {
            appendLine()
            appendLine("【可用技能目录】")
            appendLine(skillCatalog)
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
        ApprovalKind.BUDGET_LIMIT -> error("旧费用确认已失效")
        ApprovalKind.SKILL_OVERWRITE -> if (approved) "已确认此技能版本的覆盖，请继续。" else "已拒绝覆盖技能，请停止。"
        ApprovalKind.COMIC_MUTATION -> if (approved) {
            "已确认此漫画版本的操作，请核对结果，禁止重复提交。"
        } else "已拒绝漫画操作，请停止。"
    }

    private fun approvalGrant(
        pending: AgentApprovalRequest
    ): ApprovalGrant {
        val meta = safeRunCatching { json.parseToJsonElement(pending.metadataJson).jsonObject }.getOrNull()
        fun scope(key: String) = (meta?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()
            ?.takeUnless { it.isEmpty() || it == "*" }
        return when (pending.kind) {
            ApprovalKind.CHARACTER_PORTRAITS -> ApprovalGrant(
                portraitProject = scope("project_id")?.takeIf { scope("portrait_version") != null },
                portraitVersion = scope("portrait_version")
            )
            ApprovalKind.BUDGET_LIMIT -> ApprovalGrant()
            ApprovalKind.COMIC_MUTATION -> ApprovalGrant(comicScope = scope("comic_scope"))
            ApprovalKind.SKILL_OVERWRITE -> ApprovalGrant(skillScope = scope("skill_scope"))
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
        val isEpisodeScoped = obj["episode_id"] != null || obj["chapter_id"] != null || obj["chapter_number"] != null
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

    suspend fun <T : Any> runComicUiOperation(
        projectId: String, tool: String, label: String, estimate: Double,
        execute: suspend () -> T
    ): T {
        val owner = checkNotNull(toolExecutor as? RepositoryNovelToolExecutor)
        val live = checkNotNull(currentCoroutineContext()[ComicCallBudget])
        val session = _sessionState.value.sessionId
        val scope = UUID.randomUUID().toString()
        var output: T? = null
        live.verify()
        val context = ToolExecutionContext(session, projectId, modelSlotStore.approvalPolicyState.value,
            _sessionState.value.spentCny,
            onOperationSettled = { operation, delta -> recordOperationCost(session, operation, delta) })
        val result = owner.runBudgeted(projectId, scope, tool, label, estimate, context) {
            live.verify()
            output = execute()
            AgentToolExecutionResult(true, label, "{}")
        }
        check(result.ok) { result.summary }
        return checkNotNull(output)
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
        const val UNLIMITED_TOOL_ITERATIONS = 0
        const val DEFAULT_MAX_TOOL_ITERATIONS = 0
        const val DEFAULT_AUTO_COMPACT_THRESHOLD_CHARS = 120_000
        private const val MAX_RECENT_TOOL_SIGNATURES = 8

        fun canonicalizeTurnSignature(raw: List<Pair<String, String>>): List<Pair<String, String>> {
            return raw.map { (name, payload) ->
                val trimmed = payload.trim()
                val normalizedPayload = runCatching {
                    canonicalizeJsonElement(Json.parseToJsonElement(trimmed)).toString()
                }.getOrElse { trimmed.replace(Regex("\\s+"), " ") }
                name.trim() to normalizedPayload
            }
        }

        private fun canonicalizeJsonElement(el: JsonElement): JsonElement = when (el) {
            is JsonObject -> JsonObject(el.entries.sortedBy { it.key }.associate { it.key to canonicalizeJsonElement(it.value) })
            is JsonArray -> JsonArray(el.map { canonicalizeJsonElement(it) })
            else -> el
        }

        fun reconcileDirectorTurnCostCny(estimateCny: Double, usage: AgentTokenUsage?): Double {
            if (usage == null) return estimateCny
            val totalTokens = usage.totalTokens.takeIf { it > 0 }
                ?: (usage.promptTokens.coerceAtLeast(0) + usage.completionTokens.coerceAtLeast(0))
            if (totalTokens <= 0) return estimateCny
            // 按实际 token 用量（约 1 token ≈ 3 字符）折算并保留最低单次计量下限
            return estimateModelRequestCny(totalTokens * 3)
        }

        fun detectAlternatingToolCycle(history: List<List<Pair<String, String>>>): Boolean {
            val n = history.size
            for (period in 2..4) {
                if (n < period * 2) continue
                val tailA = history.subList(n - period * 2, n - period)
                val tailB = history.subList(n - period, n)
                if (tailA == tailB && tailA.toSet().size > 1) return true
            }
            return false
        }
        const val MAX_CONSECUTIVE_FAILURES = 4
        const val MAX_CONSECUTIVE_IDENTICAL_TOOL_TURNS = 6
        private const val SKIPPED_FALLBACK_JSON = """{"skipped":true}"""
        private const val LARGE_NOVEL_INLINE_THRESHOLD = 2_000
        private const val LARGE_NOVEL_PREVIEW_CHARS = 300
    }
}
