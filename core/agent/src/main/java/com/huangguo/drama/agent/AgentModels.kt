package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.ModelTimeout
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
    );

    /** Gateways may expose additional tiers; transmit the user's selection unchanged. */
    val openAiWireValue: String get() = wireValue

}

@Serializable
enum class AgentModelSlot(
    val label: String,
    val subtitle: String,
    val isRequired: Boolean
) {
    DIRECTOR(
        label = "总控漫画主编",
        subtitle = "意图理解、长篇统筹规划与漫画工具编排（需支持 Function Calling）",
        isRequired = true
    ),
    SCRIPT(
        label = "漫改编剧",
        subtitle = "原著忠实拆解、故事圣经提取与漫画分格脚本及气泡对白改编",
        isRequired = true
    ),
    IMAGE(
        label = "漫画绘图",
        subtitle = "角色设定图、场景参考图与漫画分格画稿生成",
        isRequired = false
    ),
    IMAGE_FALLBACK(
        label = "绘图兜底",
        subtitle = "主绘图模型触发审核拦截时自动切换的备用绘图模型（可绑定 Agnes 或中转别名如 group/2）",
        isRequired = false
    ),
    VISION(
        label = "视觉质检",
        subtitle = "多模态漫画一致性审核、人物造型核验与画稿瑕疵检测",
        isRequired = false
    )
}

@Serializable
enum class AgentProviderKind(val label: String) {
    OPENAI_COMPATIBLE("OpenAI 兼容"),
    GEMINI("Google Gemini"),
    ANTHROPIC("Anthropic Claude"),
    DASHSCOPE_WANX("通义万相 / 阿里百炼"),
    COMFYUI("ComfyUI 工作流"),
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
    val timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS,
    val temperature: Double = 0.2,
    val maxTokens: Int = 8192,
    val thinkingEnabled: Boolean = false,
    val thinkingEffort: AgentThinkingEffort = AgentThinkingEffort.MEDIUM,
    val manualCompactionMaxChars: Int = CompactionConfig().maxTotalChars,
    /** Optional image generation retry override (0..10); null inherits the global image config. */
    val maxRetries: Int? = null,
    /** Optional image batch failure streak limit (1..20); null inherits the global image config. */
    val maxConsecutiveFailures: Int? = null,
    /** Optional OpenAI-compatible image output size override (e.g. "960x1280"); null inherits global default. */
    val imageSize: String? = null,
    /** Optional GPT-Image quality override (e.g. "low"/"medium"/"high"/"auto"); null inherits global default. */
    val imageQuality: String? = null,
    /** Optional GPT-Image output_format override (e.g. "png"/"jpeg"/"webp"); null inherits global default. */
    val imageOutputFormat: String? = null,
    /** Optional GPT-Image input_fidelity override (e.g. "low"/"high"); null inherits global default. */
    val imageInputFidelity: String? = null,
    /** Optional OpenAI-compatible image array mode override; null inherits global default. */
    val imageUseImageArray: Boolean? = null,
    /** Optional OpenAI-compatible /images/edits multipart direct upload override; null inherits global default. */
    val imageUseEditsDirectUpload: Boolean? = null,
    /** Optional max reference images (0..10) when direct upload is enabled; null inherits global default. */
    val imageMaxReferenceImages: Int? = null,
    /** Optional custom ComfyUI API workflow JSON; null inherits global default. */
    val comfyUiWorkflowJson: String? = null,
    /** Optional estimated cost per image call in CNY (>= 0); null inherits global default. */
    val imageCostPerCallCny: Double? = null,
    val imageMagpieMode: Boolean = false,
    /** Explicit underlying image model family for relay aliases (e.g. group/t, group/2). */
    val imageModelFamily: ImageModelFamily = ImageModelFamily.AUTO
) {
    val requiresApiKey: Boolean
        get() = providerKind != AgentProviderKind.LOCAL_BUILTIN && providerKind != AgentProviderKind.COMFYUI

    fun credentialsReady(aliases: Set<String>): Boolean =
        !requiresApiKey || (apiKeyAlias.isNotBlank() && apiKeyAlias.trim() in aliases)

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
    val pauseOnBudgetLimit: Boolean = false,
    val pauseAfterChapterStoryboard: Boolean = false,
    val budgetCapCny: Double = 200.0
) {
    fun sanitized(): AgentApprovalPolicy = copy(
        pauseOnBudgetLimit = false,
        budgetCapCny = budgetCapCny.safeCny()
    )

    fun budgetApprovalLabel(): String = "费用仅统计"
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
    COMIC_MUTATION,
    SKILL_OVERWRITE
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
    val createdAtMs: Long = System.currentTimeMillis()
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
    val artifactPaths: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val nativeReplay: AgentNativeReplay? = null
)

@Serializable
data class AgentContextView(
    val sessionId: String,
    val source: List<AgentChatMessage>,
    val messages: List<AgentChatMessage>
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
    val attachedNovelFilePath: String? = null,
    val projectAspectRatio: String = "3:4",
    val approvedStoryboards: Map<String, String> = emptyMap(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val settledOperationIds: Set<String> = emptySet(),
    val compactedContext: AgentContextView? = null
) {
    fun sanitizedCosts() = copy(
        approvalPolicy = approvalPolicy.sanitized(),
        pendingApproval = pendingApproval?.takeUnless { it.kind == ApprovalKind.BUDGET_LIMIT }?.sanitized(),
        isRunning = isRunning && pendingApproval?.kind != ApprovalKind.BUDGET_LIMIT,
        activeStatusText = if (pendingApproval?.kind == ApprovalKind.BUDGET_LIMIT) "旧费用确认已取消，可重新发起任务" else activeStatusText,
        spentCny = spentCny.safeCny(),
        messages = messages.map { message ->
            val retired = pendingApproval?.takeIf { it.kind == ApprovalKind.BUDGET_LIMIT }
            message.copy(toolInvocations = message.toolInvocations.map { invocation ->
                val safe = invocation.copy(costDeltaCny = invocation.costDeltaCny.safeCny())
                if (retired != null && invocation.status == ToolCallStatus.WAITING_APPROVAL &&
                    (retired.toolInvocationId.isNullOrBlank() || invocation.id == retired.toolInvocationId)) {
                    safe.copy(status = ToolCallStatus.FAILED, summary = "旧费用确认已取消，未自动重试", payloadJson = "{}")
                } else safe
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
    val updatedAtMs: Long = 0L
)
