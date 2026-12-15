package com.huangguo.drama.agent

import kotlinx.serialization.Serializable

fun Double.safeCny(): Double = if (isFinite() && this >= 0.0) this else 0.0

@Serializable
enum class AgentThinkingEffort(
    val wireValue: String,
    val label: String,
    val shortLabel: String,
    val subtitle: String,
    val budgetTokens: Int
) {
    LOW(
        wireValue = "low",
        label = "Low · 轻量",
        shortLabel = "Low",
        subtitle = "响应最快，轻度推理（约 1K 思考预算）",
        budgetTokens = 1024
    ),
    MEDIUM(
        wireValue = "medium",
        label = "Medium · 均衡",
        shortLabel = "Medium",
        subtitle = "日常任务拆解与工具编排推荐（约 4K 思考预算）",
        budgetTokens = 4096
    ),
    HIGH(
        wireValue = "high",
        label = "High · 深度",
        shortLabel = "High",
        subtitle = "长篇复杂规划、一致性核查与多轮质检（约 10K 思考预算）",
        budgetTokens = 10240
    ),
    XHIGH(
        wireValue = "xhigh",
        label = "XHigh · 超深度",
        shortLabel = "XHigh",
        subtitle = "跨章节统筹与复杂故障分析（约 16K 思考预算）",
        budgetTokens = 16384
    ),
    MAX(
        wireValue = "max",
        label = "Max · 极限",
        shortLabel = "Max",
        subtitle = "最高推理深度与最大思考预算（约 24K 思考预算）",
        budgetTokens = 24576
    )
}

@Serializable
enum class AgentModelSlot(
    val label: String,
    val subtitle: String,
    val isRequired: Boolean
) {
    DIRECTOR(
        label = "总控导演",
        subtitle = "意图理解、长篇统筹规划与工具编排（需支持 Function Calling）",
        isRequired = true
    ),
    SCRIPT(
        label = "编剧改编",
        subtitle = "原著忠实拆解、故事圣经提取与项目画幅电影分镜脚本生成",
        isRequired = true
    ),
    IMAGE(
        label = "美术绘图",
        subtitle = "角色定妆照、场景概念图与分镜关键首帧生成",
        isRequired = false
    ),
    VIDEO(
        label = "视频渲染",
        subtitle = "图生视频 / 文生视频与首尾帧电影级镜头渲染",
        isRequired = false
    ),
    VOICE(
        label = "配音合成",
        subtitle = "角色情感对白、旁白配音与多音色语音合成",
        isRequired = false
    ),
    VISION(
        label = "视觉质检",
        subtitle = "多模态画面一致性审核、人物造型核验与穿帮检测",
        isRequired = false
    )
}

@Serializable
enum class AgentProviderKind(val label: String) {
    OPENAI_COMPATIBLE("OpenAI 兼容"),
    GEMINI("Google Gemini"),
    ANTHROPIC("Anthropic Claude"),
    KLING("可灵 AI (Kling)"),
    SEEDANCE("即梦 / 火山方舟 Seedance"),
    DASHSCOPE_WANX("通义万相 / 阿里百炼"),
    MINIMAX_HAILUO("海螺 AI / MiniMax"),
    RUNWAY("Runway Gen-3 / Gen-4"),
    CLOUD_TTS("云端情感配音 TTS"),
    LOCAL_BUILTIN("本地内置引擎 (免Key)")
}

@Serializable
data class AgentModelProfile(
    val id: String,
    val name: String,
    val providerKind: AgentProviderKind,
    val baseUrl: String,
    val modelName: String,
    val apiKeyAlias: String,
    val maxConcurrency: Int = 2,
    val rpmLimit: Int = 30,
    val timeoutSec: Int = 120,
    val temperature: Double = 0.2,
    val maxTokens: Int = 8192,
    val voiceProvider: com.huangguo.drama.domain.model.TtsProviderType? = null,
    val thinkingEnabled: Boolean = false,
    val thinkingEffort: AgentThinkingEffort = AgentThinkingEffort.MEDIUM
) {
    val requiresApiKey: Boolean
        get() = providerKind != AgentProviderKind.LOCAL_BUILTIN

    val allowsKeylessVoice: Boolean
        get() = providerKind == AgentProviderKind.CLOUD_TTS &&
            voiceProvider == com.huangguo.drama.domain.model.TtsProviderType.FISH_SPEECH &&
            com.huangguo.drama.LanOnlyCleartextInterceptor.isLanOrLocalUrl(baseUrl.trim())

    fun credentialsReady(aliases: Set<String>): Boolean =
        !requiresApiKey || allowsKeylessVoice || (apiKeyAlias.isNotBlank() && apiKeyAlias.trim() in aliases)

    fun sameConnection(kind: AgentProviderKind, url: String): Boolean = providerKind == kind &&
        AgentProviderCatalog.normalizeConnectionUrl(baseUrl) == AgentProviderCatalog.normalizeConnectionUrl(url)

    val usesReasoningChatProtocol: Boolean
        get() = providerKind == AgentProviderKind.OPENAI_COMPATIBLE &&
            // Request field compatibility only; this never gates thinking support or opt-in.
            AgentProviderCatalog.isReasoningChatModel(modelName)

    /**
     * Whether the UI may expose opt-in thinking controls.
     *
     * Thinking is opt-in for every model ID and provider. OpenAI-compatible requests send
     * `reasoning_effort` only after explicit opt-in. The upstream service decides whether the
     * selected model accepts these parameters; a model-name allowlist cannot determine that.
     */
    val supportsThinkingConfig: Boolean
        get() = true
}

@Serializable
data class AgentModelRegistryState(
    val profiles: List<AgentModelProfile> = emptyList(),
    val assignments: Map<AgentModelSlot, String> = emptyMap()
) {
    fun profileFor(slot: AgentModelSlot): AgentModelProfile? {
        val assignedId = assignments[slot]?.trim().orEmpty()
        if (assignedId.isEmpty()) return null
        return profiles.firstOrNull { it.id == assignedId }
    }
}

@Serializable
data class AgentApprovalPolicy(
    val pauseAfterCharacterPortraits: Boolean = true,
    val pauseOnBudgetLimit: Boolean = true,
    val pauseAfterChapterStoryboard: Boolean = false,
    val budgetCapCny: Double = 200.0
) {
    fun sanitized(): AgentApprovalPolicy = copy(
        budgetCapCny = budgetCapCny.safeCny()
    )

    fun budgetApprovalLabel(): String = when {
        !pauseOnBudgetLimit -> "预算审批已关闭"
        budgetCapCny.safeCny() == 0.0 -> "每次付费前审批"
        else -> String.format(java.util.Locale.ROOT, "项目累计审批阈值 ¥%.2f", budgetCapCny)
    }
}

@Serializable
enum class AgentMessageRole {
    USER,
    ASSISTANT,
    SYSTEM
}

@Serializable
enum class ToolCallStatus {
    PENDING,
    RUNNING,
    SUCCEEDED,
    FAILED,
    WAITING_APPROVAL
}

@Serializable
enum class ApprovalKind {
    CHARACTER_PORTRAITS,
    BUDGET_LIMIT,
    STORYBOARD_REVIEW,
    COMIC_MUTATION
}

@Serializable
data class AgentToolInvocation(
    val id: String,
    val toolName: String,
    val displayTitle: String,
    val argumentsJson: String = "{}",
    val status: ToolCallStatus = ToolCallStatus.PENDING,
    val summary: String = "",
    val payloadJson: String = "",
    val artifactPaths: List<String> = emptyList(),
    val previewVideoPath: String? = null,
    val costDeltaCny: Double = 0.0,
    val startedAtMs: Long = System.currentTimeMillis(),
    val finishedAtMs: Long = 0L
)

@Serializable
data class AgentApprovalRequest(
    val id: String,
    val kind: ApprovalKind,
    val title: String,
    val description: String,
    val toolInvocationId: String = "",
    val previewPaths: List<String> = emptyList(),
    val estimatedCostCny: Double = 0.0,
    val currentSpentCny: Double = 0.0,
    val budgetCapCny: Double = 0.0,
    val metadataJson: String = "{}",
    val createdAtMs: Long = System.currentTimeMillis(),
    val storyboard: StoryboardReview? = null
) {
    fun sanitized() = copy(
        estimatedCostCny = estimatedCostCny.safeCny(),
        currentSpentCny = currentSpentCny.safeCny(),
        budgetCapCny = budgetCapCny.safeCny()
    )
}

/** Keep signed provider blocks separate from display text and compacted tool summaries. */
@Serializable
data class AgentNativeReplay(
    val provider: AgentProviderKind,
    val blocks: List<kotlinx.serialization.json.JsonObject>,
    val connectionId: String = ""
)

@Serializable
data class AgentChatMessage(
    val id: String,
    val role: AgentMessageRole,
    val content: String,
    val reasoningContent: String = "",
    val toolInvocations: List<AgentToolInvocation> = emptyList(),
    val previewVideoPath: String? = null,
    val artifactPaths: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val nativeReplay: AgentNativeReplay? = null
)

@Serializable
data class AgentSessionState(
    val sessionId: String,
    val projectId: String = "",
    val projectTitle: String = "",
    val messages: List<AgentChatMessage> = emptyList(),
    val isRunning: Boolean = false,
    val activeStatusText: String = "",
    val pendingApproval: AgentApprovalRequest? = null,
    val approvalPolicy: AgentApprovalPolicy = AgentApprovalPolicy(),
    val spentCny: Double = 0.0,
    val latestPreviewVideoPath: String? = null,
    val attachedNovelFilePath: String? = null,
    val projectAspectRatio: String = "16:9",
    val approvedStoryboards: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val settledOperationIds: Set<String> = emptySet()
) {
    fun sanitizedCosts() = copy(
        approvalPolicy = approvalPolicy.sanitized(),
        pendingApproval = pendingApproval?.sanitized(),
        spentCny = spentCny.safeCny(),
        messages = messages.map { message ->
            if (message.toolInvocations.all { it.costDeltaCny.isFinite() && it.costDeltaCny >= 0.0 }) message
            else message.copy(toolInvocations = message.toolInvocations.map {
                it.copy(costDeltaCny = it.costDeltaCny.safeCny())
            })
        }
    )
}

@Serializable
data class AgentSessionSummary(
    val sessionId: String,
    val projectId: String = "",
    val projectTitle: String = "",
    val messageCount: Int = 0,
    val lastMessagePreview: String = "",
    val hasPendingApproval: Boolean = false,
    val latestPreviewVideoPath: String? = null,
    val updatedAtMs: Long = 0L
)
