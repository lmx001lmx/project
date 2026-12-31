package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import java.net.URI
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Inherited by structured tool children, never installed in the application's shared DataStore. */
class AgentExecutionConfig(
    val script: LlmModelConfig?,
    val image: ImageModelConfig?,
    val scriptProfile: AgentModelProfile? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AgentExecutionConfig>

    val selectedImage = image ?: ImageModelConfig()
}

/** 仅在批次兜底重跑协程内覆盖项目级生图路由，不干扰编剧/导演模型上下文。 */
class ImageExecutionOverrideConfig(
    val image: ImageModelConfig
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ImageExecutionOverrideConfig>
}

fun JsonObjectBuilder.putOpenAiGenerationOptions(profile: AgentModelProfile) {
    val reasoning = profile.usesReasoningChatProtocol
    if (!reasoning) put("temperature", profile.temperature.coerceIn(0.0, 2.0))
    if (profile.thinkingEnabled) {
        put("reasoning_effort", profile.thinkingEffort.openAiWireValue)
    }
    if (profile.maxTokens > 0) {
        put(if (reasoning) "max_completion_tokens" else "max_tokens", profile.maxTokens)
    }
}

/**
 * Provider kind the base URL unambiguously points at, or null when the URL gives no reliable clue
 * (custom gateways, proxies, self-hosted relays). Callers must not treat null as "OpenAI": it only
 * means "do not contradict the profile's own provider kind".
 */
internal fun confidentProviderKindFromUrl(baseUrl: String): AgentProviderKind? {
    val uri = runCatching { URI(baseUrl.trim()) }.getOrNull()
    val host = uri?.host?.lowercase()
    val path = uri?.path.orEmpty().trimEnd('/').lowercase()
    return when {
        path.endsWith("/openai") || path.endsWith("/chat/completions") -> AgentProviderKind.OPENAI_COMPATIBLE
        host == "generativelanguage.googleapis.com" || path.endsWith(":generatecontent") -> AgentProviderKind.GEMINI
        host == "api.anthropic.com" || path.endsWith("/v1/messages") -> AgentProviderKind.ANTHROPIC
        else -> null
    }
}

fun inferLlmProviderKind(baseUrl: String, providerKindId: String = ""): AgentProviderKind {
    val configuredKind = AgentProviderKind.entries.firstOrNull { it.name == providerKindId }
        ?.takeIf { it in setOf(AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC) }
    return configuredKind ?: confidentProviderKindFromUrl(baseUrl) ?: AgentProviderKind.OPENAI_COMPATIBLE
}

/**
 * The script pipeline speaks OpenAI, Anthropic and Gemini natively (see [ScriptProviderProtocol]), so
 * the slot accepts those three kinds. A base URL that clearly belongs to another protocol is still
 * rejected: binding must never disagree with what the endpoint actually speaks.
 */
fun AgentModelProfile.supportsSlot(slot: AgentModelSlot): Boolean = when (slot) {
    AgentModelSlot.SCRIPT -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC
    ) && baseUrl.isNotBlank() &&
        confidentProviderKindFromUrl(baseUrl).let { inferred -> inferred == null || inferred == providerKind }
    AgentModelSlot.DIRECTOR, AgentModelSlot.VISION -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.GEMINI, AgentProviderKind.ANTHROPIC
    )
    AgentModelSlot.IMAGE, AgentModelSlot.IMAGE_FALLBACK -> providerKind in setOf(
        AgentProviderKind.OPENAI_COMPATIBLE,
        AgentProviderKind.DASHSCOPE_WANX,
        AgentProviderKind.COMFYUI,
        AgentProviderKind.LOCAL_BUILTIN
    )
}

fun AgentModelRegistryState.withCompatibleAssignments() = copy(
    assignments = assignments.filterKeys { profileFor(it)?.supportsSlot(it) == true }
)

fun AgentModelRegistryState.requireValidBindings() {
    require(profiles.all { it.id.isNotBlank() } && profiles.distinctBy { it.id }.size == profiles.size) {
        "模型配置 ID 缺失或重复"
    }
    assignments.keys.forEach { slot ->
        require(profileFor(slot)?.supportsSlot(slot) == true) { "${slot.label}未找到兼容的模型配置，请重新绑定" }
    }
}
