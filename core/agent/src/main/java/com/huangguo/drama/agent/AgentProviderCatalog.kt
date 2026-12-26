package com.huangguo.drama.agent

import com.huangguo.drama.domain.model.ModelTimeout
import java.net.URI
import java.util.Locale

data class AgentProviderPreset(
    val id: String,
    val displayName: String,
    val shortLabel: String,
    val providerKind: AgentProviderKind,
    val defaultBaseUrl: String,
    val recommendedModel: String,
    val suggestedModels: List<String> = emptyList(),
    val defaultThinkingEnabled: Boolean = false,
    val defaultThinkingEffort: AgentThinkingEffort = AgentThinkingEffort.MEDIUM,
    val hint: String = ""
)

data class AgentProviderConnectionGroup(
    val connectionKey: String,
    val title: String,
    val providerKind: AgentProviderKind,
    val baseUrl: String,
    val apiKeyAlias: String,
    val requiresApiKey: Boolean,
    val hasStoredKey: Boolean,
    val profiles: List<AgentModelProfile>
)

data class AgentProviderProbeResult(
    val ok: Boolean,
    val latencyMs: Long = 0L,
    val models: List<String> = emptyList(),
    val message: String = ""
)

object AgentProviderCatalog {

    val PRESETS: List<AgentProviderPreset> = listOf(
        AgentProviderPreset(
            id = "preset_deepseek",
            displayName = "DeepSeek",
            shortLabel = "DeepSeek",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            defaultBaseUrl = "https://api.deepseek.com/v1",
            recommendedModel = "deepseek-chat",
            suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
            defaultThinkingEnabled = false,
            hint = "高性价比中文总控与编剧，支持 deepseek-reasoner 深度思考"
        ),
        AgentProviderPreset(
            id = "preset_openai",
            displayName = "OpenAI",
            shortLabel = "OpenAI",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            defaultBaseUrl = "https://api.openai.com/v1",
            recommendedModel = "gpt-5",
            suggestedModels = listOf("gpt-5", "gpt-4.1", "o4-mini", "gpt-4o"),
            hint = "官方接口，支持 reasoning_effort 思考档位与原生工具调用"
        ),
        AgentProviderPreset(
            id = "preset_anthropic",
            displayName = "Anthropic Claude",
            shortLabel = "Claude",
            providerKind = AgentProviderKind.ANTHROPIC,
            defaultBaseUrl = "https://api.anthropic.com/v1",
            recommendedModel = "claude-sonnet-4-5",
            suggestedModels = listOf("claude-sonnet-4-5", "claude-opus-4-1", "claude-3-7-sonnet-latest"),
            hint = "支持 Extended Thinking 思考预算与高质量长篇编排"
        ),
        AgentProviderPreset(
            id = "preset_gemini",
            displayName = "Google Gemini",
            shortLabel = "Gemini",
            providerKind = AgentProviderKind.GEMINI,
            defaultBaseUrl = "https://generativelanguage.googleapis.com",
            recommendedModel = "gemini-2.5-pro",
            suggestedModels = listOf("gemini-2.5-pro", "gemini-2.5-flash"),
            hint = "原生多模态总脑与视觉质检，支持 thinkingConfig 思考预算"
        ),
        AgentProviderPreset(
            id = "preset_openrouter",
            displayName = "OpenRouter / 聚合中转",
            shortLabel = "聚合中转",
            providerKind = AgentProviderKind.OPENAI_COMPATIBLE,
            defaultBaseUrl = "https://openrouter.ai/api/v1",
            recommendedModel = "anthropic/claude-sonnet-4",
            suggestedModels = listOf(
                "anthropic/claude-sonnet-4",
                "google/gemini-2.5-pro",
                "openai/gpt-5",
                "deepseek/deepseek-chat-v3"
            ),
            defaultThinkingEnabled = false,
            defaultThinkingEffort = AgentThinkingEffort.MEDIUM,
            hint = "一个 Key 接入多家模型，可复用连接添加多个槽位模型"
        ),
        AgentProviderPreset(
            id = "preset_dashscope",
            displayName = "阿里云百炼 / 万相绘图",
            shortLabel = "阿里百炼",
            providerKind = AgentProviderKind.DASHSCOPE_WANX,
            defaultBaseUrl = "https://dashscope.aliyuncs.com/api/v1",
            recommendedModel = "wanx2.1-t2i-turbo",
            suggestedModels = listOf("wanx2.1-t2i-turbo", "wanx2.1-t2i-plus"),
            hint = "通义万相漫画角色设定与分格画稿生成"
        ),
        AgentProviderPreset(
            id = "preset_comfyui",
            displayName = "ComfyUI 工作流 (可控批量生图)",
            shortLabel = "ComfyUI",
            providerKind = AgentProviderKind.COMFYUI,
            defaultBaseUrl = "http://127.0.0.1:8188",
            recommendedModel = "sd_xl_base_1.0.safetensors",
            suggestedModels = listOf("sd_xl_base_1.0.safetensors", "animagine-xl-3.1.safetensors", "flux1-dev-fp8.safetensors"),
            hint = "支持工作流 JSON 模板导入、角色/画风 LoRA、种子锁定、ControlNet、IP-Adapter 与高清修复"
        ),
        AgentProviderPreset(
            id = "preset_local",
            displayName = "本地免费演练引擎",
            shortLabel = "本地免Key",
            providerKind = AgentProviderKind.LOCAL_BUILTIN,
            defaultBaseUrl = "",
            recommendedModel = "local-demo-engine",
            suggestedModels = listOf("local-demo-engine"),
            hint = "免 API Key 端侧演练漫画绘图流程，零成本跑通全流程"
        )
    )

    private val reasoningChatModel = Regex("(?:gpt-5|o1|o3|o4-mini)(?:[.-].*)?")

    fun isReasoningChatModel(model: String): Boolean {
        val name = model.trim().lowercase(Locale.ROOT).removePrefix("openai/")
        return reasoningChatModel.matches(name) && "-chat" !in name && !name.startsWith("o1-preview") && !name.startsWith("o1-mini")
    }

    fun normalizeConnectionUrl(rawUrl: String): String {
        val url = rawUrl.trim()
        val uri = runCatching { URI(url) }.getOrNull() ?: return url
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return url
        val host = uri.host?.lowercase(Locale.ROOT) ?: return url
        if (uri.rawUserInfo != null) return url
        val port = when (uri.port) {
            -1 -> ""
            443 -> if (scheme == "https") "" else ":443"
            80 -> if (scheme == "http") "" else ":80"
            else -> ":${uri.port}"
        }
        // Tenant paths and query values may be case-sensitive.
        return "$scheme://$host$port${uri.rawPath.orEmpty().trimEnd('/')}" +
            (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: "")
    }

    fun isOfficialOpenAiHost(baseUrl: String): Boolean {
        val host = runCatching { URI(baseUrl.trim()).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
        return host == "api.openai.com" || host.endsWith(".openai.com")
    }

    fun groupProfilesByConnection(
        profiles: List<AgentModelProfile>,
        configuredKeyAliases: Set<String>
    ): List<AgentProviderConnectionGroup> {
        if (profiles.isEmpty()) return emptyList()
        val grouped = LinkedHashMap<String, MutableList<AgentModelProfile>>()
        profiles.forEach { profile ->
            val normUrl = normalizeConnectionUrl(profile.baseUrl)
            val key = "${profile.providerKind.name}|$normUrl|${profile.apiKeyAlias.trim()}"
            grouped.getOrPut(key) { mutableListOf() }.add(profile)
        }
        return grouped.map { (key, list) ->
            val first = list.first()
            val requiresKey = list.any { it.requiresApiKey }
            val alias = first.apiKeyAlias.trim()
            val hasKey = !requiresKey || (alias.isNotEmpty() && alias in configuredKeyAliases)
            AgentProviderConnectionGroup(
                connectionKey = key,
                title = inferConnectionTitle(first),
                providerKind = first.providerKind,
                baseUrl = first.baseUrl.trim(),
                apiKeyAlias = alias,
                requiresApiKey = requiresKey,
                hasStoredKey = hasKey,
                profiles = list
            )
        }
    }

    fun inferConnectionTitle(profile: AgentModelProfile): String {
        val normUrl = normalizeConnectionUrl(profile.baseUrl)
        val matchedPreset = PRESETS.firstOrNull { preset ->
            preset.defaultBaseUrl.isNotBlank() &&
                normUrl.startsWith(normalizeConnectionUrl(preset.defaultBaseUrl)) &&
                preset.providerKind == profile.providerKind
        }
        if (matchedPreset != null) return matchedPreset.displayName
        val host = runCatching { URI(profile.baseUrl.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() }
        return when {
            profile.providerKind == AgentProviderKind.LOCAL_BUILTIN -> "本地免费演练引擎"
            host != null -> "${profile.providerKind.label} · $host"
            else -> profile.providerKind.label
        }
    }

    fun buildTemplateProfileFromPreset(
        preset: AgentProviderPreset,
        existingAlias: String? = null
    ): AgentModelProfile {
        val suffix = java.util.UUID.randomUUID().toString()
        val alias = existingAlias?.trim()?.takeIf { it.isNotEmpty() }
            ?: if (preset.providerKind == AgentProviderKind.LOCAL_BUILTIN || preset.providerKind == AgentProviderKind.COMFYUI) ""
            else "key_${preset.id}_$suffix"
        return AgentModelProfile(
            id = "profile_${preset.id}_$suffix",
            name = "${preset.shortLabel} · ${preset.recommendedModel}",
            providerKind = preset.providerKind,
            baseUrl = preset.defaultBaseUrl,
            modelName = preset.recommendedModel,
            apiKeyAlias = alias,
            thinkingEnabled = preset.defaultThinkingEnabled,
            thinkingEffort = preset.defaultThinkingEffort
        )
    }

    fun buildSiblingProfileForConnection(group: AgentProviderConnectionGroup): AgentModelProfile {
        val suffix = java.util.UUID.randomUUID().toString()
        val baseProfile = group.profiles.firstOrNull()
        return AgentModelProfile(
            id = "profile_${group.providerKind.name.lowercase(Locale.ROOT)}_$suffix",
            name = "${group.title} · 新模型",
            providerKind = group.providerKind,
            baseUrl = group.baseUrl,
            modelName = "",
            apiKeyAlias = group.apiKeyAlias,
            maxConcurrency = baseProfile?.maxConcurrency ?: 2,
            rpmLimit = baseProfile?.rpmLimit ?: 30,
            timeoutSec = baseProfile?.timeoutSec ?: ModelTimeout.DEFAULT_SECONDS,
            temperature = baseProfile?.temperature ?: 0.2,
            maxTokens = baseProfile?.maxTokens ?: 8192
        )
    }
}
