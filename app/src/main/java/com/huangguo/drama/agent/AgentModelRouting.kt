package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import java.net.URI
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Inherited by structured tool children, never installed in the application's shared DataStore. */
internal class AgentExecutionConfig(
    val script: LlmModelConfig?,
    val image: ImageModelConfig?,
    val video: VideoModelConfig?,
    val concurrency: Int?,
    val voice: TtsModelConfig?,
    val scriptProfile: AgentModelProfile? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AgentExecutionConfig>

    // Only callers outside an Agent execution inherit the workbench's default route.
    val selectedVideo = video ?: VideoModelConfig(VideoProviderType.LOCAL_DEMO)
    val selectedImage = image ?: ImageModelConfig()
    val selectedVoice = voice ?: TtsModelConfig()
}

internal fun JsonObjectBuilder.putOpenAiGenerationOptions(profile: AgentModelProfile) {
    val reasoning = profile.usesReasoningChatProtocol
    if (!reasoning) put("temperature", profile.temperature.coerceIn(0.0, 2.0))
    if (reasoning && profile.thinkingEnabled) {
        put("reasoning_effort", when (profile.thinkingEffort) {
            AgentThinkingEffort.LOW -> "low"
            AgentThinkingEffort.MEDIUM -> "medium"
            AgentThinkingEffort.HIGH, AgentThinkingEffort.MAX -> "high"
        })
    }
    if (profile.maxTokens > 0) {
        val limit = if (reasoning && profile.thinkingEnabled && profile.thinkingEffort == AgentThinkingEffort.MAX)
            maxOf(profile.maxTokens, 16384) else profile.maxTokens
        put(if (reasoning) "max_completion_tokens" else "max_tokens", limit)
    }
}

internal fun inferLlmProviderKind(baseUrl: String): AgentProviderKind {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
    val host = uri?.host?.lowercase()
    val path = uri?.path.orEmpty().trimEnd('/').lowercase()
    return when {
        path.endsWith("/openai") || path.endsWith("/chat/completions") -> AgentProviderKind.OPENAI_COMPATIBLE
        host == "generativelanguage.googleapis.com" || path.endsWith(":generatecontent") -> AgentProviderKind.GEMINI
        host == "api.anthropic.com" || path.endsWith("/v1/messages") -> AgentProviderKind.ANTHROPIC
        else -> AgentProviderKind.OPENAI_COMPATIBLE
    }
}

internal fun AgentModelProfile.supportsSlot(slot: AgentModelSlot): Boolean = when (slot) {
    AgentModelSlot.SCRIPT -> providerKind == AgentProviderKind.OPENAI_COMPATIBLE &&
        baseUrl.isNotBlank() && inferLlmProviderKind(baseUrl) == AgentProviderKind.OPENAI_COMPATIBLE
    AgentModelSlot.DIRECTOR, AgentModelSlot.VISION -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC
    )
    AgentModelSlot.IMAGE -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.DASHSCOPE_WANX, AgentProviderKind.LOCAL_BUILTIN
    )
    AgentModelSlot.VIDEO -> providerKind !in setOf(
        AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC, AgentProviderKind.CLOUD_TTS
    )
    AgentModelSlot.VOICE -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.CLOUD_TTS, AgentProviderKind.DASHSCOPE_WANX,
        AgentProviderKind.MINIMAX_HAILUO, AgentProviderKind.LOCAL_BUILTIN
    )
}

internal fun AgentModelRegistryState.withCompatibleAssignments() = copy(
    assignments = assignments.filterKeys { profileFor(it)?.supportsSlot(it) == true }
)

internal fun AgentModelRegistryState.requireValidBindings() {
    require(profiles.all { it.id.isNotBlank() } && profiles.distinctBy { it.id }.size == profiles.size) {
        "模型配置 ID 缺失或重复"
    }
    assignments.keys.forEach { slot ->
        require(profileFor(slot)?.supportsSlot(slot) == true) { "${slot.label}未找到兼容的模型配置，请重新绑定" }
    }
}
