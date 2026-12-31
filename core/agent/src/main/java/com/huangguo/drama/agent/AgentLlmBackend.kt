package com.huangguo.drama.agent

import kotlinx.serialization.Serializable
import java.io.File

data class AgentToolSpec(
    val name: String,
    val displayTitle: String,
    val description: String,
    val parametersSchemaJson: String
)

data class AgentLlmToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

data class AgentLlmMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<AgentLlmToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null,
    val nativeReplay: AgentNativeReplay? = null
)

@Serializable
data class AgentTokenUsage(
    val promptTokens: Int = 0,
    val completionTokens: Int = 0,
    val totalTokens: Int = 0,
    val reasoningTokens: Int = 0
) {
    operator fun plus(other: AgentTokenUsage): AgentTokenUsage = AgentTokenUsage(
        promptTokens = (promptTokens.coerceAtLeast(0).toLong() + other.promptTokens.coerceAtLeast(0).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        completionTokens = (completionTokens.coerceAtLeast(0).toLong() + other.completionTokens.coerceAtLeast(0).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        totalTokens = (totalTokens.coerceAtLeast(0).toLong() + other.totalTokens.coerceAtLeast(0).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        reasoningTokens = (reasoningTokens.coerceAtLeast(0).toLong() + other.reasoningTokens.coerceAtLeast(0).toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    )
}

data class AgentLlmTurnResult(
    val content: String,
    val reasoningContent: String = "",
    val toolCalls: List<AgentLlmToolCall> = emptyList(),
    val finishReason: String = "",
    val nativeReplay: AgentNativeReplay? = null,
    val usage: AgentTokenUsage? = null
)

@Serializable
data class VisionDefectBox(
    val label: String = "",
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f
)

data class VisionInspectionResult(
    val passed: Boolean,
    val score: Int,
    val summary: String,
    val issues: List<String> = emptyList(),
    val rawResponse: String = "",
    val reviewError: Boolean = false,
    val defectBoxes: List<VisionDefectBox> = emptyList(),
    val rubricScores: Map<String, Int> = emptyMap(),
    val safetyRefusal: Boolean = false,
    val observedStates: List<com.huangguo.drama.domain.model.CharacterSceneState> = emptyList()
)

@Serializable
data class ComicStyleExtractionDraft(
    val prompt: String,
    val negativePrompt: String = "",
    val toneProfile: String = "",
    val accentPaletteHex: List<String> = emptyList(),
    val suggestedStyleWeight: Float = 0.7f,
    val suggestedGrain: Float = 0f,
    val suggestedVignette: Float = 0f,
    val line: String = "",
    val tone: String = "",
    val texture: String = "",
    val detail: String = "",
    val avoid: String = ""
)

/**
 * 可注入的大模型后端接口，便于在单测中确定性地驱动多步 ReAct 工具循环、审批暂停与恢复。
 */
interface AgentLlmBackend {
    suspend fun completeWithTools(
        profile: AgentModelProfile,
        apiKey: String,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): AgentLlmTurnResult

    suspend fun completeWithToolsStreaming(
        profile: AgentModelProfile,
        apiKey: String,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>,
        onTextDelta: (String) -> Unit = {}
    ): AgentLlmTurnResult = completeWithTools(profile, apiKey, messages, tools)

    suspend fun extractComicStyle(profile: AgentModelProfile, apiKey: String, images: List<String>): String =
        throw UnsupportedOperationException("当前视觉后端不支持画风提取")

    suspend fun extractComicStyleProfile(
        profile: AgentModelProfile,
        apiKey: String,
        images: List<String>
    ): ComicStyleExtractionDraft = ComicStyleExtractionDraft(
        prompt = extractComicStyle(profile, apiKey, images)
    )

    suspend fun compareComicImages(
        profile: AgentModelProfile, apiKey: String, imagePath: String,
        expectedDescription: String, referencePaths: List<String>
    ): VisionInspectionResult = throw UnsupportedOperationException("当前视觉后端不支持多图对照")

    suspend fun inspectImageWithVision(
        profile: AgentModelProfile,
        apiKey: String,
        imageFile: File,
        expectedDescription: String
    ): VisionInspectionResult

    suspend fun inspectImage(
        profile: AgentModelProfile,
        apiKey: String,
        imagePath: String,
        expectedDescription: String
    ): VisionInspectionResult = inspectImageWithVision(
        profile = profile,
        apiKey = apiKey,
        imageFile = File(imagePath),
        expectedDescription = expectedDescription
    )
}
