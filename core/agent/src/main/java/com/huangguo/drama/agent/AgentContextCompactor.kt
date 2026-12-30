package com.huangguo.drama.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 上下文智能压缩配置。
 */
data class CompactionConfig(
    val maxTotalChars: Int = 48_000,
    val preserveRecentMessages: Int = 10,
    val maxSingleToolSummaryChars: Int = 1_200,
    val maxCompactedDigestChars: Int = 6_000
)

/**
 * 上下文智能压缩结果。
 */
data class CompactionResult(
    val messages: List<AgentChatMessage>,
    val compactedCount: Int,
    val estimatedCharsBefore: Int,
    val estimatedCharsAfter: Int,
    val summaryMessage: String
)

/**
 * 长篇小说多轮导演 Agent 上下文智能压缩器（纯 Kotlin 无状态工具对象）。
 *
 * 解决多轮工具调用与长篇小说改编导致上下文超限（HTTP 400）的问题：
 * 1. 对超长单条工具输出（`payloadJson` / `summary`）执行头尾保留式安全截断并标注 `[已截断]`；
 * 2. 完整保留最近 `preserveRecentMessages` 条消息的对话与工具调用关联；
 * 3. 将较早的历史消息提取为高密度结构化摘要，折叠为单条 `AgentMessageRole.SYSTEM` 消息；
 * 4. 严格控制输出总字符数，支持多轮重复压缩（幂等可重入）。
 */
object AgentContextCompactor {

    const val TRUNCATED_MARKER = "[已截断]"
    const val SUMMARY_HEADER = "【导演历史上下文压缩摘要】"
    private const val COMPACTED_SUMMARY_MESSAGE_ID = "sys_compacted_context_digest"

    private const val SECTION_USER_GOALS = "## 1. 用户核心要求"
    private const val SECTION_ASSETS = "## 2. 项目/角色/章节与漫画产物路径"
    private const val SECTION_APPROVALS = "## 3. 关键审批决定"
    private const val SECTION_FAILURES = "## 4. 失败教训"
    private const val SECTION_TOOLS = "## 5. 已执行工具概览"
    private const val SECTION_CONSTRAINTS = "## 6. 制作约束与锁定状态"

    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val pathKeys = setOf(
        "output_path", "output_mp4_path",
        "file_path",
        "image_path",
        "portrait_path",
        "keyframe_path", "exported_pdf_path", "exported_cbz_path", "exported_cover_path", "rendered_path", "rendered_page_path",
        "path"
    )

    private val mediaPathRegex = Regex(
        """(?:/[^\s"'`,;)}\]]+\.(?:mp4|mov|mkv|webm|png|jpg|jpeg|webp|pdf|cbz|wav|mp3|m4a|srt|ass|json))""",
        RegexOption.IGNORE_CASE
    )

    private val uriRegex = Regex(
        """(?:content|file)://[^\s"'`,;)}\]]+""",
        RegexOption.IGNORE_CASE
    )

    private val approvalKeywords = listOf(
        "已确认",
        "已批准",
        "批准",
        "未通过",
        "拒绝",
        "修改意见",
        "放行令牌",
        "预算放行",
        "审批"
    )

    private val failureKeywords = listOf(
        "执行遇到异常",
        "失败",
        "错误",
        "超时",
        "HTTP 400",
        "HTTP 429",
        "HTTP 500",
        "context_length_exceeded"
    )

    private val appearanceKeywords = listOf(
        "发型",
        "瞳色",
        "身份锁定",
        "面容锁定",
        "锁脸",
        "appearance",
        "face_lock",
        "identity_lock"
    )

    private val appearanceJsonKeys = setOf(
        "appearance",
        "appearance_anchor",
        "appearance_lock",
        "locked_appearance",
        "face_lock",
        "identity_lock",
        "hair",
        "hairstyle",
        "hair_style",
        "eye_color"
    )

    private val pendingOrFailedPanelStatuses = setOf(
        "failed",
        "pending",
        "needs_redraw",
        "error"
    )

    private val completedPanelStatuses = setOf(
        "ready",
        "succeeded",
        "done",
        "completed",
        "ok"
    )

    private val clauseSplitRegex = Regex("""[。！？；;\n]+""")
    private val modelOverrideRegex = Regex(
        """model_override["']?\s*[:=]\s*["']?([A-Za-z0-9._/-]+)""",
        RegexOption.IGNORE_CASE
    )
    private val wardrobeStateRegex = Regex(
        """wardrobe_state["']?\s*[:=]\s*["']?([A-Za-z0-9_.\u4e00-\u9fa5/-]+)""",
        RegexOption.IGNORE_CASE
    )

    /**
     * 精确估算消息正文 + `reasoningContent` + `toolInvocations`（`argumentsJson`、`summary`、`payloadJson`）总字符数。
     */
    fun estimateChars(messages: List<AgentChatMessage>): Int {
        var total = 0
        for (message in messages) {
            total += estimateMessageChars(message)
        }
        return total
    }

    /**
     * 判断当前对话历史是否需要触发压缩或超长工具结果截断。
     */
    fun needsCompaction(
        messages: List<AgentChatMessage>,
        config: CompactionConfig = CompactionConfig()
    ): Boolean {
        if (messages.isEmpty()) return false
        val safeMaxTotal = config.maxTotalChars.coerceAtLeast(0)
        val safeMaxToolChars = config.maxSingleToolSummaryChars.coerceAtLeast(0)
        val safePreserveRecent = config.preserveRecentMessages.coerceAtLeast(0)
        if (estimateChars(messages) > safeMaxTotal) return true
        return hasOversizedToolInvocation(messages, safeMaxToolChars, safePreserveRecent)
    }

    /**
     * 执行上下文智能压缩，保证输出总字符数严格受控且幂等可重入。
     */
    fun compact(
        messages: List<AgentChatMessage>,
        projectTitle: String = "",
        config: CompactionConfig = CompactionConfig()
    ): CompactionResult {
        val beforeChars = estimateChars(messages)
        if (messages.isEmpty()) {
            return CompactionResult(
                messages = emptyList(),
                compactedCount = 0,
                estimatedCharsBefore = 0,
                estimatedCharsAfter = 0,
                summaryMessage = ""
            )
        }

        val safeMaxTotal = config.maxTotalChars.coerceAtLeast(0)
        val safePreserveRecent = config.preserveRecentMessages.coerceAtLeast(0)
        val safeMaxToolChars = config.maxSingleToolSummaryChars.coerceAtLeast(0)
        val safeMaxDigestChars = config.maxCompactedDigestChars.coerceAtLeast(0)

        if (!needsCompaction(messages, config)) {
            return CompactionResult(
                messages = messages,
                compactedCount = 0,
                estimatedCharsBefore = beforeChars,
                estimatedCharsAfter = beforeChars,
                summaryMessage = ""
            )
        }

        // 阶段 1：对较早消息的超长单条 toolInvocations.summary / payloadJson 执行头尾保留式安全截断，
        // 最近 preserveRecentMessages 条消息的完整工具输出保持原样。
        val toolTrimmedMessages = truncateOversizedToolInvocations(
            messages = messages,
            maxSingleToolChars = safeMaxToolChars,
            preserveRecent = safePreserveRecent
        )
        val afterToolTrimChars = estimateChars(toolTrimmedMessages)
        if (afterToolTrimChars <= safeMaxTotal) {
            return CompactionResult(
                messages = toolTrimmedMessages,
                compactedCount = 0,
                estimatedCharsBefore = beforeChars,
                estimatedCharsAfter = afterToolTrimChars,
                summaryMessage = ""
            )
        }

        // 阶段 2：寻找安全切分点，将较早历史消息折叠为高密度结构化 SYSTEM 摘要
        val splitIdx = findSafeSplitIndex(
            messages = toolTrimmedMessages,
            preserveRecent = safePreserveRecent,
            maxTotalChars = safeMaxTotal
        )

        var workingMessages: MutableList<AgentChatMessage>
        var compactedCount = 0
        var summaryText = ""

        if (splitIdx > 0) {
            // 从原始 JSON 提取关键事实，避免丢失位于超长字段后的项目、角色与路径。
            val olderMessages = messages.subList(0, splitIdx)
            val recentMessages = toolTrimmedMessages.subList(splitIdx, toolTrimmedMessages.size)
            val rawDigest = buildStructuredDigest(
                olderMessages = olderMessages,
                projectTitle = projectTitle.trim()
            )
            val digestBudget = minOf(safeMaxDigestChars, safeMaxTotal)
            summaryText = truncateTextHeadTail(rawDigest, digestBudget)
            compactedCount = olderMessages.size

            workingMessages = ArrayList(recentMessages.size + 1)
            if (summaryText.isNotEmpty()) {
                workingMessages.add(
                    AgentChatMessage(
                        id = COMPACTED_SUMMARY_MESSAGE_ID,
                        role = AgentMessageRole.SYSTEM,
                        content = summaryText,
                        createdAtMs = olderMessages.lastOrNull()?.createdAtMs ?: 0L
                    )
                )
            }
            workingMessages.addAll(recentMessages)
        } else {
            workingMessages = toolTrimmedMessages.toMutableList()
        }

        // 阶段 3：若保留窗口本身仍超过预算，按影响最小优先级渐进压缩以确保总字符数严格受控
        if (estimateChars(workingMessages) > safeMaxTotal) {
            val enforced = enforceStrictCharBudget(
                messages = workingMessages,
                maxTotalChars = safeMaxTotal,
                maxSingleToolChars = safeMaxToolChars
            )
            workingMessages = enforced.toMutableList()
            val updatedSummary = workingMessages.firstOrNull {
                it.id == COMPACTED_SUMMARY_MESSAGE_ID && it.role == AgentMessageRole.SYSTEM
            }?.content.orEmpty()
            if (compactedCount > 0) {
                summaryText = updatedSummary
            }
        }

        val afterChars = estimateChars(workingMessages)
        return CompactionResult(
            messages = workingMessages,
            compactedCount = compactedCount,
            estimatedCharsBefore = beforeChars,
            estimatedCharsAfter = afterChars,
            summaryMessage = summaryText
        )
    }

    private fun estimateMessageChars(message: AgentChatMessage): Int {
        var total = message.content.length + message.reasoningContent.length
        total += message.nativeReplay?.blocks?.sumOf { it.toString().length } ?: 0
        for (inv in message.toolInvocations) {
            total += inv.argumentsJson.length + inv.summary.length + inv.payloadJson.length
        }
        return total
    }

    private fun hasOversizedToolInvocation(
        messages: List<AgentChatMessage>,
        maxSingleToolChars: Int,
        preserveRecent: Int
    ): Boolean {
        val protectedFromIndex = (messages.size - preserveRecent).coerceAtLeast(0)
        for (index in 0 until protectedFromIndex) {
            for (inv in messages[index].toolInvocations) {
                if (inv.summary.length > maxSingleToolChars || inv.payloadJson.length > maxSingleToolChars) {
                    return true
                }
            }
        }
        return false
    }

    private fun truncateOversizedToolInvocations(
        messages: List<AgentChatMessage>,
        maxSingleToolChars: Int,
        preserveRecent: Int
    ): List<AgentChatMessage> {
        val protectedFromIndex = (messages.size - preserveRecent).coerceAtLeast(0)
        return messages.mapIndexed { index, message ->
            if (index >= protectedFromIndex || message.toolInvocations.none {
                    it.summary.length > maxSingleToolChars || it.payloadJson.length > maxSingleToolChars
                }
            ) {
                message
            } else {
                message.copy(
                    toolInvocations = message.toolInvocations.map { inv ->
                        val nextSummary = if (inv.summary.length > maxSingleToolChars) {
                            truncateTextHeadTail(inv.summary, maxSingleToolChars)
                        } else {
                            inv.summary
                        }
                        val nextPayload = if (inv.payloadJson.length > maxSingleToolChars) {
                            compactJson(inv.payloadJson, maxSingleToolChars)
                        } else {
                            inv.payloadJson
                        }
                        if (nextSummary == inv.summary && nextPayload == inv.payloadJson) {
                            inv
                        } else {
                            inv.copy(summary = nextSummary, payloadJson = nextPayload)
                        }
                    }
                )
            }
        }
    }

    /**
     * 寻找安全的切分点：
     * - `messages[0 until splitIdx]` 折叠为摘要；
     * - `messages[splitIdx until size]` 完整保留（至少保留 `preserveRecent` 条，优先对齐到 USER 边界）。
     */
    private fun findSafeSplitIndex(
        messages: List<AgentChatMessage>,
        preserveRecent: Int,
        maxTotalChars: Int
    ): Int {
        val total = messages.size
        if (total == 0) return 0
        if (preserveRecent == 0) return total
        if (total <= preserveRecent) return 0

        val baseSplit = (total - preserveRecent).coerceIn(1, total)

        // 若 baseSplit 落在 ASSISTANT 消息上且前一条是 USER（且不会把预算撑爆），向左微调 1 步以保留完整用户问答轮次
        if (baseSplit > 1 &&
            messages[baseSplit].role == AgentMessageRole.ASSISTANT &&
            messages[baseSplit - 1].role == AgentMessageRole.USER
        ) {
            val candidateRecentChars = estimateChars(messages.subList(baseSplit - 1, total))
            if (candidateRecentChars <= maxTotalChars) {
                return baseSplit - 1
            }
        }
        return baseSplit
    }

    private fun buildStructuredDigest(
        olderMessages: List<AgentChatMessage>,
        projectTitle: String
    ): String {
        val userGoals = LinkedHashSet<String>()
        val projectInfos = LinkedHashSet<String>()
        val characterInfos = LinkedHashSet<String>()
        val chapterInfos = LinkedHashSet<String>()
        val artifactPaths = LinkedHashSet<String>()
        val approvalDecisions = LinkedHashSet<String>()
        val failureLessons = LinkedHashSet<String>()
        val toolOverview = LinkedHashSet<String>()
        val appearanceAnchors = LinkedHashSet<String>()
        val pendingOrFailedPanels = LinkedHashSet<String>()
        val modelOverrides = LinkedHashSet<String>()
        val wardrobeStates = LinkedHashSet<String>()

        var resolvedProjectTitle = projectTitle

        for (msg in olderMessages) {
            // 识别并继承已有压缩摘要，避免多轮重入时丢失早期事实或产生嵌套标题
            if (msg.role == AgentMessageRole.SYSTEM && msg.content.startsWith(SUMMARY_HEADER)) {
                mergePreviousDigest(
                    previousDigest = msg.content,
                    userGoals = userGoals,
                    projectInfos = projectInfos,
                    characterInfos = characterInfos,
                    chapterInfos = chapterInfos,
                    artifactPaths = artifactPaths,
                    approvalDecisions = approvalDecisions,
                    failureLessons = failureLessons,
                    toolOverview = toolOverview,
                    appearanceAnchors = appearanceAnchors,
                    pendingOrFailedPanels = pendingOrFailedPanels,
                    modelOverrides = modelOverrides,
                    wardrobeStates = wardrobeStates
                )
                continue
            }

            collectMessagePaths(msg, artifactPaths)
            extractProductionConstraintsFromText(
                text = msg.content,
                appearanceAnchors = appearanceAnchors,
                modelOverrides = modelOverrides,
                wardrobeStates = wardrobeStates
            )

            when (msg.role) {
                AgentMessageRole.USER -> {
                    val clean = normalizeSingleLine(msg.content)
                    if (clean.isNotEmpty()) {
                        if (isApprovalMessage(clean)) {
                            approvalDecisions.add(truncateInline(clean, 140))
                        } else {
                            userGoals.add(truncateInline(clean, 120))
                        }
                    }
                }
                AgentMessageRole.SYSTEM -> {
                    val clean = normalizeSingleLine(msg.content)
                    if (clean.isNotEmpty()) {
                        userGoals.add(truncateInline(clean, 120))
                    }
                }
                AgentMessageRole.ASSISTANT -> {
                    val clean = normalizeSingleLine(msg.content)
                    if (clean.isNotEmpty() && isFailureText(clean)) {
                        failureLessons.add(truncateInline(clean, 140))
                    }
                    for (inv in msg.toolInvocations) {
                        val extractedTitle = extractFromToolInvocation(
                            invocation = inv,
                            projectInfos = projectInfos,
                            characterInfos = characterInfos,
                            chapterInfos = chapterInfos,
                            artifactPaths = artifactPaths,
                            approvalDecisions = approvalDecisions,
                            failureLessons = failureLessons,
                            toolOverview = toolOverview,
                            appearanceAnchors = appearanceAnchors,
                            pendingOrFailedPanels = pendingOrFailedPanels,
                            modelOverrides = modelOverrides,
                            wardrobeStates = wardrobeStates
                        )
                        if (resolvedProjectTitle.isBlank() && extractedTitle.isNotBlank()) {
                            resolvedProjectTitle = extractedTitle
                        }
                    }
                }
            }
        }

        return buildString {
            appendLine(SUMMARY_HEADER)
            if (resolvedProjectTitle.isNotBlank()) {
                appendLine("项目：《$resolvedProjectTitle》")
            }
            appendLine("已折叠较早历史消息：${olderMessages.size} 条")

            if (userGoals.isNotEmpty()) {
                appendLine()
                appendLine(SECTION_USER_GOALS)
                userGoals.take(6).forEach { appendLine("- $it") }
            }

            if (projectInfos.isNotEmpty() ||
                characterInfos.isNotEmpty() ||
                chapterInfos.isNotEmpty() ||
                artifactPaths.isNotEmpty()
            ) {
                appendLine()
                appendLine(SECTION_ASSETS)
                if (projectInfos.isNotEmpty()) {
                    appendLine("- 项目信息：${projectInfos.take(4).joinToString("；")}")
                }
                if (characterInfos.isNotEmpty()) {
                    appendLine("- 角色信息：${characterInfos.take(10).joinToString("、")}")
                }
                if (chapterInfos.isNotEmpty()) {
                    appendLine("- 章节/分集：${chapterInfos.take(12).joinToString("；")}")
                }
                if (artifactPaths.isNotEmpty()) {
                    appendLine("- 漫画与产物路径：${artifactPaths.take(16).joinToString(" | ")}")
                }
            }

            if (approvalDecisions.isNotEmpty()) {
                appendLine()
                appendLine(SECTION_APPROVALS)
                approvalDecisions.take(6).forEach { appendLine("- $it") }
            }

            if (failureLessons.isNotEmpty()) {
                appendLine()
                appendLine(SECTION_FAILURES)
                failureLessons.take(6).forEach { appendLine("- $it") }
            }

            if (toolOverview.isNotEmpty()) {
                appendLine()
                appendLine(SECTION_TOOLS)
                toolOverview.take(10).forEach { appendLine("- $it") }
            }

            if (appearanceAnchors.isNotEmpty() ||
                pendingOrFailedPanels.isNotEmpty() ||
                modelOverrides.isNotEmpty() ||
                wardrobeStates.isNotEmpty()
            ) {
                appendLine()
                appendLine(SECTION_CONSTRAINTS)
                if (appearanceAnchors.isNotEmpty()) {
                    appendLine("- 外观/身份锁定：${appearanceAnchors.take(8).joinToString("；")}")
                }
                if (pendingOrFailedPanels.isNotEmpty()) {
                    appendLine("- 待处理/失败分格：${pendingOrFailedPanels.take(16).joinToString("、")}")
                }
                if (modelOverrides.isNotEmpty()) {
                    appendLine("- 模型覆盖(model_override)：${modelOverrides.take(8).joinToString("；")}")
                }
                if (wardrobeStates.isNotEmpty()) {
                    appendLine("- 服装状态(wardrobe_state)：${wardrobeStates.take(8).joinToString("；")}")
                }
            }
        }.trim()
    }

    private fun mergePreviousDigest(
        previousDigest: String,
        userGoals: MutableSet<String>,
        projectInfos: MutableSet<String>,
        characterInfos: MutableSet<String>,
        chapterInfos: MutableSet<String>,
        artifactPaths: MutableSet<String>,
        approvalDecisions: MutableSet<String>,
        failureLessons: MutableSet<String>,
        toolOverview: MutableSet<String>,
        appearanceAnchors: MutableSet<String>,
        pendingOrFailedPanels: MutableSet<String>,
        modelOverrides: MutableSet<String>,
        wardrobeStates: MutableSet<String>
    ) {
        var currentSection = ""
        for (rawLine in previousDigest.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith(SUMMARY_HEADER) || line.startsWith("已折叠较早历史消息：")) {
                continue
            }
            if (line.startsWith("## ")) {
                currentSection = line
                continue
            }
            if (line.startsWith("项目：")) {
                val value = line.removePrefix("项目：").trim()
                if (value.isNotEmpty()) projectInfos.add(value)
                continue
            }
            val item = line.removePrefix("-").trim()
            if (item.isEmpty()) continue
            when (currentSection) {
                SECTION_USER_GOALS -> userGoals.add(item)
                SECTION_ASSETS -> when {
                    item.startsWith("项目信息：") -> {
                        item.removePrefix("项目信息：").split("；").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { projectInfos.add(it) }
                    }
                    item.startsWith("角色信息：") -> {
                        item.removePrefix("角色信息：").split("、").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { characterInfos.add(it) }
                    }
                    item.startsWith("章节/分集：") -> {
                        item.removePrefix("章节/分集：").split("；").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { chapterInfos.add(it) }
                    }
                    item.startsWith("漫画与产物路径：") || item.startsWith("成片与产物路径：") -> {
                        item.removePrefix("漫画与产物路径：").removePrefix("成片与产物路径：").split("|").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { artifactPaths.add(it) }
                    }
                    else -> projectInfos.add(item)
                }
                SECTION_APPROVALS -> approvalDecisions.add(item)
                SECTION_FAILURES -> failureLessons.add(item)
                SECTION_TOOLS -> toolOverview.add(item)
                SECTION_CONSTRAINTS -> when {
                    item.startsWith("外观/身份锁定：") -> {
                        item.removePrefix("外观/身份锁定：").split("；").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { appearanceAnchors.add(it) }
                    }
                    item.startsWith("待处理/失败分格：") -> {
                        item.removePrefix("待处理/失败分格：").split("、").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { pendingOrFailedPanels.add(it) }
                    }
                    item.startsWith("模型覆盖(model_override)：") -> {
                        item.removePrefix("模型覆盖(model_override)：").split("；").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { modelOverrides.add(it) }
                    }
                    item.startsWith("服装状态(wardrobe_state)：") -> {
                        item.removePrefix("服装状态(wardrobe_state)：").split("；").map { it.trim() }
                            .filter { it.isNotEmpty() }.forEach { wardrobeStates.add(it) }
                    }
                    else -> appearanceAnchors.add(item)
                }
            }
        }
    }

    private fun collectMessagePaths(
        msg: AgentChatMessage,
        artifactPaths: MutableSet<String>
    ) {
        msg.artifactPaths.map { it.trim() }.filter { it.isNotEmpty() }.forEach { artifactPaths.add(it) }
        extractRegexPaths(msg.content, artifactPaths)
        for (inv in msg.toolInvocations) {
            inv.artifactPaths.map { it.trim() }.filter { it.isNotEmpty() }.forEach { artifactPaths.add(it) }
            extractRegexPaths(inv.summary, artifactPaths)
            extractRegexPaths(inv.payloadJson, artifactPaths)
        }
    }

    private fun extractFromToolInvocation(
        invocation: AgentToolInvocation,
        projectInfos: MutableSet<String>,
        characterInfos: MutableSet<String>,
        chapterInfos: MutableSet<String>,
        artifactPaths: MutableSet<String>,
        approvalDecisions: MutableSet<String>,
        failureLessons: MutableSet<String>,
        toolOverview: MutableSet<String>,
        appearanceAnchors: MutableSet<String>,
        pendingOrFailedPanels: MutableSet<String>,
        modelOverrides: MutableSet<String>,
        wardrobeStates: MutableSet<String>
    ): String {
        var foundProjectTitle = ""
        val label = invocation.displayTitle.ifBlank { invocation.toolName }
        val cleanSummary = normalizeSingleLine(invocation.summary)

        if (cleanSummary.isNotEmpty()) {
            toolOverview.add("$label(${invocation.status.name}): ${truncateInline(cleanSummary, 100)}")
        } else {
            toolOverview.add("$label(${invocation.status.name})")
        }
        extractProductionConstraintsFromText(
            text = invocation.summary,
            appearanceAnchors = appearanceAnchors,
            modelOverrides = modelOverrides,
            wardrobeStates = wardrobeStates
        )

        if (invocation.status == ToolCallStatus.WAITING_APPROVAL || isApprovalMessage(cleanSummary)) {
            approvalDecisions.add("$label：${truncateInline(cleanSummary.ifBlank { "触发审批门控" }, 140)}")
        }

        val payloadObj = parseJsonObjectOrNull(invocation.payloadJson)
        val argsObj = parseJsonObjectOrNull(invocation.argumentsJson)
        val invocationFailed = invocation.status == ToolCallStatus.FAILED

        if (invocationFailed) {
            val errorDetail = extractErrorDetail(payloadObj).ifBlank { cleanSummary }.ifBlank { "执行失败" }
            failureLessons.add("$label 失败：${truncateInline(errorDetail, 140)}")
        }

        if (payloadObj != null) {
            val projectId = payloadObj.stringField("project_id")
            val explicitTitle = payloadObj.stringField("project_title")
            val isEpisodeScoped = (payloadObj.containsKey("episode_id") || payloadObj.containsKey("chapter_id")) || payloadObj.containsKey("chapter_number")
            val fallbackTitle = if (!isEpisodeScoped) payloadObj.stringField("title") else ""
            val title = explicitTitle.ifBlank { fallbackTitle }
            if (title.isNotBlank()) {
                foundProjectTitle = title
            }
            if (projectId.isNotBlank() || title.isNotBlank()) {
                val desc = buildString {
                    if (title.isNotBlank()) append("《$title》")
                    if (projectId.isNotBlank()) {
                        if (isNotEmpty()) append(" ")
                        append("id=$projectId")
                    }
                }
                projectInfos.add(desc)
            }

            extractCharacterNames(payloadObj, characterInfos)
            extractChapterInfo(payloadObj, chapterInfos)
            extractJsonPaths(payloadObj, artifactPaths)
            extractProductionConstraintsFromJson(
                element = payloadObj,
                appearanceAnchors = appearanceAnchors,
                pendingOrFailedPanels = pendingOrFailedPanels,
                modelOverrides = modelOverrides,
                wardrobeStates = wardrobeStates,
                parentFailed = invocationFailed
            )
        } else if (invocation.payloadJson.isNotBlank()) {
            extractProductionConstraintsFromText(
                text = invocation.payloadJson,
                appearanceAnchors = appearanceAnchors,
                modelOverrides = modelOverrides,
                wardrobeStates = wardrobeStates
            )
        }

        if (argsObj != null) {
            extractChapterInfo(argsObj, chapterInfos)
            extractProductionConstraintsFromJson(
                element = argsObj,
                appearanceAnchors = appearanceAnchors,
                pendingOrFailedPanels = pendingOrFailedPanels,
                modelOverrides = modelOverrides,
                wardrobeStates = wardrobeStates,
                parentFailed = invocationFailed
            )
        } else if (invocation.argumentsJson.isNotBlank()) {
            extractProductionConstraintsFromText(
                text = invocation.argumentsJson,
                appearanceAnchors = appearanceAnchors,
                modelOverrides = modelOverrides,
                wardrobeStates = wardrobeStates
            )
        }

        return foundProjectTitle
    }

    private fun extractCharacterNames(obj: JsonObject, out: MutableSet<String>) {
        obj.stringField("character_name").takeIf { it.isNotBlank() }?.let { out.add(it) }
        val charArray = (obj["characters"] as? JsonArray) ?: (obj["character_names"] as? JsonArray)
        if (charArray != null) {
            for (elem in charArray) {
                when (elem) {
                    is JsonPrimitive -> elem.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
                    is JsonObject -> {
                        val name = elem.stringField("name").ifBlank { elem.stringField("character_name") }
                        if (name.isNotBlank()) out.add(name)
                    }
                    else -> Unit
                }
            }
        }
        val totalChars = obj.stringField("total_characters")
        if (totalChars.isNotBlank() && out.isEmpty()) {
            out.add("共 $totalChars 名角色")
        }
    }

    private fun extractChapterInfo(obj: JsonObject, out: MutableSet<String>) {
        val chapterNo = obj.stringField("chapter_number")
        val episodeId = obj.stringField("episode_id").ifBlank { obj.stringField("chapter_id") }
        val chapterTitle = obj.stringField("chapter_title")
            .ifBlank { obj.stringField("episode_title") }
            .ifBlank {
                if (chapterNo.isNotBlank() || episodeId.isNotBlank()) obj.stringField("title") else ""
            }
        if (chapterNo.isNotBlank() || episodeId.isNotBlank() || chapterTitle.isNotBlank()) {
            val parts = mutableListOf<String>()
            if (chapterNo.isNotBlank()) parts.add("第${chapterNo}章")
            if (chapterTitle.isNotBlank()) parts.add(chapterTitle)
            if (episodeId.isNotBlank()) parts.add("ep=$episodeId")
            out.add(parts.joinToString(" "))
        }
        when (val chapterIdsElem = obj["chapter_ids"]) {
            is JsonArray -> {
                val ids = chapterIdsElem.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                if (ids.isNotEmpty()) {
                    out.add("chapter_ids=[${ids.take(16).joinToString(", ")}]")
                }
            }
            is JsonPrimitive -> {
                val raw = chapterIdsElem.contentOrNull?.trim().orEmpty()
                if (raw.isNotEmpty()) out.add("chapter_ids=$raw")
            }
            else -> Unit
        }
        val panelId = obj.stringField("panel_id")
        if (panelId.isNotBlank()) {
            out.add("panel_id=$panelId")
        }
        when (val panelIdsElem = obj["panel_ids"]) {
            is JsonArray -> {
                val ids = panelIdsElem.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
                if (ids.isNotEmpty()) {
                    out.add("panel_ids=[${ids.take(16).joinToString(", ")}]")
                }
            }
            is JsonPrimitive -> {
                val raw = panelIdsElem.contentOrNull?.trim().orEmpty()
                if (raw.isNotEmpty()) out.add("panel_ids=$raw")
            }
            else -> Unit
        }
        val chapterCount = obj.stringField("chapter_count")
        if (chapterCount.isNotBlank()) {
            out.add("共 $chapterCount 章")
        }
    }

    private fun extractProductionConstraintsFromJson(
        element: JsonElement,
        appearanceAnchors: MutableSet<String>,
        pendingOrFailedPanels: MutableSet<String>,
        modelOverrides: MutableSet<String>,
        wardrobeStates: MutableSet<String>,
        scopeHint: String = "",
        inPanelsArray: Boolean = false,
        parentFailed: Boolean = false,
        depth: Int = 0
    ) {
        if (depth > 4) return
        when (element) {
            is JsonObject -> {
                val panelId = element.stringField("panel_id").ifBlank {
                    if (inPanelsArray) element.stringField("id") else ""
                }
                val charName = element.stringField("character_name").ifBlank {
                    element.stringField("name")
                }
                val localScope = panelId.ifBlank { charName }.ifBlank { scopeHint }

                val rawStatus = element.stringField("status").lowercase()
                val needsRedraw = element.stringField("needs_redraw").equals("true", ignoreCase = true)
                if (panelId.isNotBlank()) {
                    val safePanelId = sanitizeListToken(panelId, "、")
                    when {
                        rawStatus in pendingOrFailedPanelStatuses ->
                            pendingOrFailedPanels.add("$safePanelId(${rawStatus.uppercase()})")
                        needsRedraw ->
                            pendingOrFailedPanels.add("$safePanelId(NEEDS_REDRAW)")
                        parentFailed && rawStatus !in completedPanelStatuses ->
                            pendingOrFailedPanels.add("$safePanelId(FAILED)")
                    }
                }
                if (rawStatus in pendingOrFailedPanelStatuses || (parentFailed && rawStatus !in completedPanelStatuses)) {
                    val tag = if (rawStatus in pendingOrFailedPanelStatuses) rawStatus.uppercase() else "FAILED"
                    when (val idsElem = element["panel_ids"]) {
                        is JsonArray -> idsElem.forEach { elem ->
                            val id = (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            if (id.isNotEmpty()) {
                                pendingOrFailedPanels.add("${sanitizeListToken(id, "、")}($tag)")
                            }
                        }
                        is JsonPrimitive -> {
                            val id = idsElem.contentOrNull?.trim().orEmpty()
                            if (id.isNotEmpty()) {
                                pendingOrFailedPanels.add("${sanitizeListToken(id, "、")}($tag)")
                            }
                        }
                        else -> Unit
                    }
                }

                for (key in listOf("failed_panel_ids", "pending_panel_ids", "redraw_panel_ids")) {
                    val tag = when (key) {
                        "failed_panel_ids" -> "FAILED"
                        "pending_panel_ids" -> "PENDING"
                        else -> "NEEDS_REDRAW"
                    }
                    when (val idsElem = element[key]) {
                        is JsonArray -> idsElem.forEach { elem ->
                            val id = (elem as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            if (id.isNotEmpty()) {
                                pendingOrFailedPanels.add("${sanitizeListToken(id, "、")}($tag)")
                            }
                        }
                        is JsonPrimitive -> {
                            val id = idsElem.contentOrNull?.trim().orEmpty()
                            if (id.isNotEmpty()) {
                                pendingOrFailedPanels.add("${sanitizeListToken(id, "、")}($tag)")
                            }
                        }
                        else -> Unit
                    }
                }

                val modelOverride = element.stringField("model_override")
                if (modelOverride.isNotBlank()) {
                    val clean = sanitizeConstraintValue(modelOverride, 80)
                    val entry = if (localScope.isNotBlank()) "$localScope:model_override=$clean" else "model_override=$clean"
                    modelOverrides.add(entry)
                }

                val wardrobeState = element.stringField("wardrobe_state")
                if (wardrobeState.isNotBlank()) {
                    val clean = sanitizeConstraintValue(wardrobeState, 80)
                    val entry = if (localScope.isNotBlank()) "$localScope:wardrobe_state=$clean" else "wardrobe_state=$clean"
                    wardrobeStates.add(entry)
                }

                for ((key, value) in element) {
                    val lowerKey = key.lowercase()
                    if (lowerKey in appearanceJsonKeys && value is JsonPrimitive) {
                        val rawVal = value.contentOrNull?.trim().orEmpty()
                        if (rawVal.isNotEmpty()) {
                            val cleanVal = sanitizeConstraintValue(rawVal, 100)
                            val prefix = when {
                                localScope.isNotBlank() && lowerKey in setOf("appearance", "appearance_anchor") -> "$localScope："
                                localScope.isNotBlank() -> "$localScope[$key]："
                                else -> "$key："
                            }
                            appearanceAnchors.add(prefix + cleanVal)
                        }
                    } else if (value is JsonObject || value is JsonArray) {
                        extractProductionConstraintsFromJson(
                            element = value,
                            appearanceAnchors = appearanceAnchors,
                            pendingOrFailedPanels = pendingOrFailedPanels,
                            modelOverrides = modelOverrides,
                            wardrobeStates = wardrobeStates,
                            scopeHint = localScope,
                            inPanelsArray = lowerKey == "panels" || lowerKey.endsWith("_panels"),
                            parentFailed = false,
                            depth = depth + 1
                        )
                    }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    if (item is JsonObject || item is JsonArray) {
                        extractProductionConstraintsFromJson(
                            element = item,
                            appearanceAnchors = appearanceAnchors,
                            pendingOrFailedPanels = pendingOrFailedPanels,
                            modelOverrides = modelOverrides,
                            wardrobeStates = wardrobeStates,
                            scopeHint = scopeHint,
                            inPanelsArray = inPanelsArray,
                            parentFailed = false,
                            depth = depth + 1
                        )
                    }
                }
            }
            else -> Unit
        }
    }

    private fun extractProductionConstraintsFromText(
        text: String,
        appearanceAnchors: MutableSet<String>,
        modelOverrides: MutableSet<String>,
        wardrobeStates: MutableSet<String>
    ) {
        if (text.isBlank()) return
        val hasAppearanceKeyword = appearanceKeywords.any { text.contains(it, ignoreCase = true) }
        if (hasAppearanceKeyword) {
            for (rawClause in clauseSplitRegex.split(text)) {
                val clause = normalizeSingleLine(rawClause)
                if (clause.isEmpty()) continue
                if (appearanceKeywords.any { clause.contains(it, ignoreCase = true) }) {
                    appearanceAnchors.add(sanitizeConstraintValue(clause, 100))
                }
            }
        }
        var foundModelOverride = false
        for (match in modelOverrideRegex.findAll(text)) {
            val value = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (value.isNotEmpty()) {
                modelOverrides.add("model_override=${sanitizeConstraintValue(value, 80)}")
                foundModelOverride = true
            }
        }
        if (!foundModelOverride && text.contains("model_override", ignoreCase = true)) {
            clauseSplitRegex.split(text).map(::normalizeSingleLine)
                .firstOrNull { it.contains("model_override", ignoreCase = true) }
                ?.let { modelOverrides.add(sanitizeConstraintValue(it, 100)) }
        }
        var foundWardrobe = false
        for (match in wardrobeStateRegex.findAll(text)) {
            val value = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (value.isNotEmpty()) {
                wardrobeStates.add("wardrobe_state=${sanitizeConstraintValue(value, 80)}")
                foundWardrobe = true
            }
        }
        if (!foundWardrobe && text.contains("wardrobe_state", ignoreCase = true)) {
            clauseSplitRegex.split(text).map(::normalizeSingleLine)
                .firstOrNull { it.contains("wardrobe_state", ignoreCase = true) }
                ?.let { wardrobeStates.add(sanitizeConstraintValue(it, 100)) }
        }
    }

    private fun sanitizeConstraintValue(value: String, maxChars: Int): String {
        val cleaned = normalizeSingleLine(value).replace('；', '，')
        return truncateInline(cleaned, maxChars)
    }

    private fun sanitizeListToken(value: String, delimiter: String): String {
        return normalizeSingleLine(value).replace(delimiter, ",")
    }

    private fun extractJsonPaths(element: JsonElement, out: MutableSet<String>) {
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    if (value is JsonPrimitive) {
                        val text = value.contentOrNull?.trim().orEmpty()
                        if (text.isNotEmpty() && (key in pathKeys || uriRegex.containsMatchIn(text))) {
                            out.add(text)
                        }
                    } else if (value is JsonObject || value is JsonArray) {
                        extractJsonPaths(value, out)
                    }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    if (item is JsonPrimitive) {
                        val text = item.contentOrNull?.trim().orEmpty()
                        if (mediaPathRegex.containsMatchIn(text) || uriRegex.containsMatchIn(text)) {
                            out.add(text)
                        }
                    } else {
                        extractJsonPaths(item, out)
                    }
                }
            }
            else -> Unit
        }
    }

    private fun extractErrorDetail(payloadObj: JsonObject?): String {
        if (payloadObj == null) return ""
        return payloadObj.stringField("error")
            .ifBlank { payloadObj.stringField("message") }
            .ifBlank { payloadObj.stringField("reason") }
    }

    private fun extractRegexPaths(text: String, out: MutableSet<String>) {
        if (text.isBlank()) return
        for (match in mediaPathRegex.findAll(text)) {
            out.add(match.value)
        }
        for (match in uriRegex.findAll(text)) {
            out.add(match.value)
        }
    }

    private fun enforceStrictCharBudget(
        messages: List<AgentChatMessage>,
        maxTotalChars: Int,
        maxSingleToolChars: Int
    ): List<AgentChatMessage> {
        val current = messages.toMutableList()

        // Strip replay before changing signed calls, retaining their text, tool results and artifacts.
        var remaining = estimateChars(current)
        if (remaining > maxTotalChars) {
            val history = current.listIterator()
            while (remaining > maxTotalChars && history.hasNext()) {
                val turn = history.next()
                if (turn.nativeReplay == null) continue
                val stripped = turn.copy(nativeReplay = null)
                remaining -= estimateMessageChars(turn) - estimateMessageChars(stripped)
                history.set(stripped)
            }
        }

        // 步骤 3.1：优先清理保留消息的 reasoningContent（内部推理链，不影响工具调用与核心语义）
        for (i in current.indices) {
            if (estimateChars(current) <= maxTotalChars) return current
            val msg = current[i]
            if (msg.reasoningContent.isNotEmpty()) {
                val excess = estimateChars(current) - maxTotalChars
                val keepLen = (msg.reasoningContent.length - excess).coerceAtLeast(0)
                current[i] = msg.copy(
                    reasoningContent = if (keepLen == 0) "" else truncateTextHeadTail(msg.reasoningContent, keepLen)
                )
            }
        }

        // 步骤 3.2：压缩 SYSTEM 摘要消息以腾出空间
        val summaryIdx = current.indexOfFirst {
            it.id == COMPACTED_SUMMARY_MESSAGE_ID && it.role == AgentMessageRole.SYSTEM
        }
        if (summaryIdx >= 0 && estimateChars(current) > maxTotalChars) {
            val summaryMsg = current[summaryIdx]
            val excess = estimateChars(current) - maxTotalChars
            val targetLen = (summaryMsg.content.length - excess).coerceAtLeast(0)
            current[summaryIdx] = summaryMsg.copy(
                content = truncateTextHeadTail(summaryMsg.content, targetLen)
            )
        }

        // 步骤 3.3：进一步收缩工具字段（从较早消息开始）
        val tightToolCap = minOf(maxSingleToolChars, (maxTotalChars / 4).coerceAtLeast(0))
        for (i in current.indices) {
            if (estimateChars(current) <= maxTotalChars) return current
            val msg = current[i]
            if (msg.toolInvocations.isNotEmpty()) {
                current[i] = msg.copy(
                    toolInvocations = msg.toolInvocations.map { inv ->
                        inv.copy(
                            summary = truncateTextHeadTail(inv.summary, tightToolCap),
                            payloadJson = compactJson(inv.payloadJson, tightToolCap),
                            argumentsJson = compactJson(inv.argumentsJson, tightToolCap.coerceAtLeast(2))
                        )
                    }
                )
            }
        }

        // 步骤 3.4：若极端预算下仍超限，从最早消息起逐条精确裁剪 content 与工具字段至严格 <= maxTotalChars
        for (i in current.indices) {
            var excess = estimateChars(current) - maxTotalChars
            if (excess <= 0) return current
            var msg = current[i]

            if (msg.toolInvocations.isNotEmpty()) {
                val shrunkInvs = msg.toolInvocations.mapNotNull { inv ->
                    if (excess <= 0) {
                        inv
                    } else {
                        val newPayload = compactJson(inv.payloadJson, (inv.payloadJson.length - excess).coerceAtLeast(0))
                        excess -= inv.payloadJson.length - newPayload.length
                        val (newSummary, d2) = shrinkField(inv.summary, excess)
                        excess -= d2
                        val newArgs = compactJson(inv.argumentsJson, (inv.argumentsJson.length - excess).coerceAtLeast(2))
                        excess -= inv.argumentsJson.length - newArgs.length
                        // 极小预算下连 {} 也放不下时，成对移除调用及结果。
                        if (excess > 0) {
                            excess -= newArgs.length
                            return@mapNotNull null
                        }
                        inv.copy(
                            payloadJson = newPayload,
                            summary = newSummary,
                            argumentsJson = newArgs
                        )
                    }
                }
                msg = msg.copy(toolInvocations = shrunkInvs)
            }

            if (excess > 0 && msg.content.isNotEmpty()) {
                val (newContent, _) = shrinkField(msg.content, excess)
                msg = msg.copy(content = newContent)
            }
            current[i] = msg
        }

        return current
    }

    private fun shrinkField(text: String, neededReduction: Int): Pair<String, Int> {
        if (text.isEmpty() || neededReduction <= 0) return text to 0
        val targetLen = (text.length - neededReduction).coerceAtLeast(0)
        val truncated = truncateTextHeadTail(text, targetLen)
        val reduced = (text.length - truncated.length).coerceAtLeast(0)
        return truncated to reduced
    }

    /** 按字段压缩 JSON，优先保留短字段及其原有顺序，绝不直接切开 JSON 文本。 */
    fun compactJson(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        if (maxChars < 2) return ""
        val obj = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        val marker = JsonPrimitive(TRUNCATED_MARKER)
        if (obj != null) {
            val fields = obj.toMutableMap()
            var size = obj.toString().length
            val lengths = fields.mapValues { it.value.toString().length }
            for ((key, length) in lengths.entries.sortedByDescending { it.value }) {
                if (size <= maxChars) break
                if (length <= marker.toString().length) continue
                fields[key] = marker
                size -= length - marker.toString().length
            }
            if (size <= maxChars) return JsonObject(fields).toString()
        }
        // 数组、文本或键名本身超限时，把头尾片段转义后封装为合法对象。
        var budget = maxChars - 14
        while (budget >= TRUNCATED_MARKER.length) {
            val preview = JsonPrimitive(truncateTextHeadTail(text, budget))
            val result = JsonObject(mapOf("preview" to preview)).toString()
            if (result.length <= maxChars) return result
            budget -= maxOf(result.length - maxChars, budget / 4)
        }
        return "{}"
    }

    /**
     * 安全头尾截断：保留开头与结尾关键字段并插入 `[已截断]` 标注，保证输出长度严格 `<= maxChars` 且不截断 UTF-16 代理对。
     */
    fun truncateTextHeadTail(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        if (maxChars <= TRUNCATED_MARKER.length) {
            return TRUNCATED_MARKER.take(maxChars)
        }

        val separator = "\n...$TRUNCATED_MARKER...\n"
        if (maxChars <= separator.length + 4) {
            val headCap = (maxChars - TRUNCATED_MARKER.length).coerceAtLeast(0)
            return safeHeadSlice(text, headCap) + TRUNCATED_MARKER
        }

        val available = maxChars - separator.length
        val headLen = ((available * 65L) / 100).toInt().coerceAtLeast(1)
        val tailLen = (available - headLen).coerceAtLeast(1)
        val head = safeHeadSlice(text, headLen)
        val tail = safeTailSlice(text, tailLen)
        return head + separator + tail
    }

    fun safeHeadSlice(text: String, length: Int): String {
        if (length <= 0) return ""
        if (length >= text.length) return text
        val cut = if (text[length - 1].isHighSurrogate()) length - 1 else length
        return text.substring(0, cut.coerceAtLeast(0))
    }

    private fun safeTailSlice(text: String, length: Int): String {
        if (length <= 0) return ""
        if (length >= text.length) return text
        val rawStart = text.length - length
        val start = if (rawStart > 0 && text[rawStart].isLowSurrogate()) rawStart + 1 else rawStart
        return text.substring(start.coerceAtMost(text.length))
    }

    private fun parseJsonObjectOrNull(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { lenientJson.parseToJsonElement(raw).jsonObject }.getOrNull()
    }

    private fun JsonObject.stringField(key: String): String {
        return (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    }

    private fun normalizeSingleLine(text: String): String {
        return text.replace(Regex("\\s+"), " ").trim()
    }

    private fun truncateInline(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        return safeHeadSlice(text, (maxChars - 1).coerceAtLeast(0)) + "…"
    }

    private fun isApprovalMessage(text: String): Boolean {
        return approvalKeywords.any { text.contains(it) }
    }

    private fun isFailureText(text: String): Boolean {
        return failureKeywords.any { text.contains(it, ignoreCase = true) }
    }
}
