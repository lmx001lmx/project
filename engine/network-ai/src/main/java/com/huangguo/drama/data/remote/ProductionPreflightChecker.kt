package com.huangguo.drama.data.remote

import com.huangguo.drama.NetworkAddresses
import com.huangguo.drama.agent.AgentModelProfile
import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.agent.AgentProviderKind
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.confidentProviderKindFromUrl
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.supportsSlot
import com.huangguo.drama.data.chapterDisplayLabel
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.domain.PromptSafetyLintChecker
import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageHostMode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LlmModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.ConnectException
import kotlin.coroutines.coroutineContext
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.UnknownServiceException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

data class PreflightProfile(val profile: AgentModelProfile, val hasApiKey: Boolean, val apiKey: String = "") {
    override fun toString(): String = "PreflightProfile(profile=${profile.id}, hasApiKey=$hasApiKey)"
}

data class PreflightAgentSlots(
    val director: PreflightProfile? = null,
    val vision: PreflightProfile? = null,
    val script: PreflightProfile? = null,
    val image: PreflightProfile? = null,
    val imageFallback: PreflightProfile? = null
)

enum class PreflightStatus {
    READY,
    LOCAL_FALLBACK,
    WARN,
    ERROR
}

data class PreflightCheckItem(
    val stage: String,
    val providerName: String,
    val status: PreflightStatus,
    val latencyMs: Long = 0L,
    val detail: String,
    val actionHint: String = ""
)

typealias PreflightItem = PreflightCheckItem
typealias PreflightIssue = PreflightCheckItem

data class PreflightReport(
    val overallScore: Int,
    val readyForCloudProduction: Boolean,
    val checkedAt: Long,
    val items: List<PreflightCheckItem>,
    val summary: String
)

/**
 * 真实 API 全链路联调体检引擎：
 * 依次诊断核心生产环节（编剧模型、漫画绘图、服务健康记录、图床外链），
 * 并支持针对漫改项目执行画幅、全书故事圣经与忠实拆章就绪度检查。
 */
class ProductionPreflightChecker(
    httpClient: OkHttpClient = defaultPreflightClient()
) {
    private val probeClient: OkHttpClient = httpClient.newBuilder()
        .sameOriginRedirects()
        .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    suspend fun runPreflightCheck(
        imageConfig: ImageModelConfig,
        imageHostConfig: ImageHostConfig,
        llmConfig: LlmModelConfig,
        probeRemote: Boolean = true,
        project: DramaProject? = null,
        episodes: List<EpisodeEntity> = emptyList(),
        continuityWarnings: List<Pair<String, String>> = emptyList(),
        shots: List<StoryboardShot> = emptyList(),
        circuitBreakerHealths: List<ProviderHealthStatus> = emptyList(),
        agentSlots: PreflightAgentSlots? = null,
    ): PreflightReport {
        val llmItem = checkLlmStage(llmConfig, probeRemote)
        val imageItem = checkImageStage(imageConfig, probeRemote)
        val imageHostItem = checkImageHostStage(imageHostConfig)

        val slotItems = agentSlots?.let { slots ->
            buildList {
                add(checkSlot(AgentModelSlot.DIRECTOR, slots.director, probeRemote))
                if (slots.script != null) {
                    add(checkSlot(AgentModelSlot.SCRIPT, slots.script, probeRemote))
                }
                add(checkSlot(AgentModelSlot.IMAGE, slots.image, probeRemote))
                if (slots.imageFallback != null) {
                    add(checkSlot(AgentModelSlot.IMAGE_FALLBACK, slots.imageFallback, probeRemote))
                }
                add(checkSlot(AgentModelSlot.VISION, slots.vision, probeRemote))
            }
        }.orEmpty()
        val baseItems = listOf(
            llmItem,
            imageItem,
            imageHostItem
        )
        val longFormItems = if (project != null) {
            checkLongFormReadiness(project = project, llmConfig = llmConfig)
        } else {
            emptyList()
        }
        val continuityItems = if (continuityWarnings.isNotEmpty()) {
            checkContinuityReadiness(episodes = episodes, continuityWarnings = continuityWarnings)
        } else {
            emptyList()
        }
        val promptSafetyItems = if (shots.isNotEmpty()) {
            checkPromptSafetyReadiness(shots)
        } else {
            emptyList()
        }
        val circuitBreakerItems = buildCircuitBreakerPreflightItems(circuitBreakerHealths)
        val allCloudKeysBlank = llmConfig.apiKey.isBlank() &&
            (imageConfig.providerType == ImageProviderType.LOCAL_KEYFRAME || !imageConfig.isReadyForRemote())
        val cloudAuthItems = if (allCloudKeysBlank) {
            listOf(
                PreflightCheckItem(
                    stage = "云端生产配置",
                    providerName = "云端模型 API Key",
                    status = PreflightStatus.ERROR,
                    detail = "当前编剧和绘图配置均无法调用云端模型。",
                    actionHint = "如需云端制作，请在「模型与密钥 → 导演与模型分工」中配置总导演/编剧与绘图槽位的接口地址和 API Key。"
                )
            )
        } else {
            emptyList()
        }
        val items = baseItems + slotItems + cloudAuthItems + longFormItems + continuityItems + promptSafetyItems + circuitBreakerItems

        val overallScore = computeOverallScore(
            llmItem = llmItem,
            imageItem = imageItem,
            imageHostItem = imageHostItem,
            promptSafetyItems = promptSafetyItems,
            slotItems = slotItems,
            circuitBreakerItems = circuitBreakerItems
        )

        val readyForCloudProduction =
            !allCloudKeysBlank &&
                llmItem.status != PreflightStatus.ERROR &&
                llmItem.status != PreflightStatus.LOCAL_FALLBACK &&
                imageItem.status != PreflightStatus.ERROR &&
                imageItem.status != PreflightStatus.LOCAL_FALLBACK &&
                imageHostItem.status != PreflightStatus.ERROR &&
                slotItems.none { it.status == PreflightStatus.ERROR } &&
                circuitBreakerItems.none { it.status == PreflightStatus.ERROR } &&
                longFormItems.none { it.status == PreflightStatus.ERROR }

        val summary = buildSummary(
            items = items,
            readyForCloudProduction = readyForCloudProduction
        )

        return PreflightReport(
            overallScore = overallScore,
            readyForCloudProduction = readyForCloudProduction,
            checkedAt = System.currentTimeMillis(),
            items = items,
            summary = summary
        )
    }

    private suspend fun checkSlot(slot: AgentModelSlot, configured: PreflightProfile?, probeRemote: Boolean): PreflightCheckItem {
        val profile = configured?.profile
        val issue = when {
            configured == null || profile == null -> "尚未绑定模型"
            !profile.supportsSlot(slot) -> "模型协议不兼容"
            profile.modelName.isBlank() -> "缺少模型名称"
            !isValidHttpUrl(profile.baseUrl) -> "接口地址无效"
            profile.requiresApiKey && !configured.hasApiKey -> "缺少 API Key"
            else -> null
        }
        val item = PreflightCheckItem(
            stage = slot.label,
            providerName = profile?.name.orEmpty().ifBlank { slot.label },
            status = when {
                issue == null -> PreflightStatus.READY
                slot.isRequired || slot == AgentModelSlot.IMAGE -> PreflightStatus.ERROR
                else -> PreflightStatus.WARN
            },
            detail = issue ?: "配置完整，未验证远端鉴权",
            actionHint = if (issue == null) "" else "请前往模型中心检查${slot.label}配置"
        )
        val checked = if (issue == null && probeRemote && profile != null &&
            profile.providerKind == AgentProviderKind.COMFYUI
        ) {
            val probe = ComfyUiImageClient(HttpAdapterSupport(probeClient)).probe(
                ImageModelConfig(
                    providerType = ImageProviderType.COMFYUI,
                    baseUrl = profile.baseUrl,
                    modelName = profile.modelName,
                    apiKey = configured.apiKey.orEmpty()
                )
            )
            PreflightCheckItem(
                stage = slot.label,
                providerName = profile.name.ifBlank { slot.label },
                status = if (probe.success) PreflightStatus.READY else PreflightStatus.ERROR,
                latencyMs = probe.latencyMs,
                detail = if (probe.success) probe.message else "ComfyUI 不可达：${probe.message}",
                actionHint = if (probe.success) "" else "请确认 ComfyUI 已启动且地址/端口可访问"
            )
        } else if (issue == null && probeRemote && profile != null &&
            profile.providerKind !in setOf(AgentProviderKind.LOCAL_BUILTIN, AgentProviderKind.DASHSCOPE_WANX) &&
            (!profile.requiresApiKey || configured?.apiKey?.isNotBlank() == true)) {
            probeModelsEndpoint(slot.label, profile.name, profile.baseUrl, configured?.apiKey.orEmpty(), slot.label,
                scriptChatProtocol(profile.providerKind))
        } else item
        return applyPublicCleartextWarningIfNeeded(checked, profile?.baseUrl.orEmpty())
    }

    fun checkLongFormReadiness(
        project: DramaProject,
        llmConfig: LlmModelConfig,
    ): List<PreflightCheckItem> {
        val ratio = project.aspectRatio.trim()
        val aspect = ComicAspectRatio.entries.firstOrNull { it.ratio == ratio || it.name.equals(ratio, true) }
        val aspectItem = PreflightCheckItem(
            stage = STAGE_LONGFORM_ASPECT,
            providerName = aspect?.displayName ?: ratio.ifBlank { "未指定画幅" },
            status = if (aspect == null) PreflightStatus.WARN else PreflightStatus.READY,
            detail = if (aspect == null) "无法识别漫画画幅，请在项目设置中重新选择" else "已启用${aspect.displayName}"
        )

        val storyBible = project.storyBibleNotes.trim()
        val storyBibleItem = when {
            storyBible.isBlank() -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.WARN,
                detail = "尚未沉淀全书故事圣经（storyBibleNotes 为空），多章连制可能出现设定漂移",
                actionHint = "建议补充世界观、核心人物关系、视觉基调与关键伏笔，供各章忠实拆镜共享"
            )
            storyBible.length < MIN_STORY_BIBLE_CHARS -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.WARN,
                detail = "全书故事圣经内容较简略（仅 ${storyBible.length} 字），建议补充核心设定",
                actionHint = "建议完善人物外貌锚点、时代背景与主线脉络，提升跨章一致性"
            )
            else -> PreflightCheckItem(
                stage = STAGE_LONGFORM_STORY_BIBLE,
                providerName = "全书设定圣经",
                status = PreflightStatus.READY,
                detail = "已沉淀全书故事圣经（${storyBible.length} 字），跨章世界观与人物设定已锁定"
            )
        }

        val llmProviderName = llmConfig.providerLabel.ifBlank { "OpenAI 兼容编剧模型" }
        val llmApiKey = llmConfig.apiKey.trim()
        val llmBaseUrl = llmConfig.baseUrl.trim()
        val faithfulLlmItem = when {
            llmApiKey.isBlank() -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "未配置编剧模型 API Key，忠实拆章仅能使用本地规则切分",
                actionHint = "配置 DeepSeek / Qwen 等长上下文编剧模型 API Key 可实现高保真小说忠实分镜拆解"
            )
            !isValidHttpUrl(llmBaseUrl) -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.ERROR,
                detail = "编剧模型 Base URL 格式无效：${llmBaseUrl.ifBlank { "未填写" }}",
                actionHint = "请将编剧模型 Base URL 修正为以 http:// 或 https:// 开头的有效地址"
            )
            else -> PreflightCheckItem(
                stage = STAGE_LONGFORM_FAITHFUL_LLM,
                providerName = llmProviderName,
                status = PreflightStatus.READY,
                detail = "云端编剧模型已就绪（模型：${llmConfig.modelName.ifBlank { "默认" }}），支持长篇章节忠实拆镜"
            )
        }

        return listOf(aspectItem, storyBibleItem, faithfulLlmItem)
    }

    /**
     * 跨章服化道/角色/道具状态连续性预警检查：
     * 在存在跨章状态冲突时输出清晰可定位的 WARN 项；无冲突时返回空列表，零侵入。
     */
    fun checkContinuityReadiness(
        episodes: List<EpisodeEntity>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        val episodeLabelsById = episodes.associate { ep ->
            ep.id.trim() to chapterDisplayLabel(ep.episodeNumber, ep.title)
        }
        return buildContinuityPreflightIssues(
            episodeLabelsById = episodeLabelsById,
            continuityWarnings = continuityWarnings
        )
    }

    /**
     * 接受领域模型中的章节列表。
     */
    @JvmName("checkContinuityReadinessDomain")
    fun checkContinuityReadiness(
        episodes: List<Episode>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        val episodeLabelsById = episodes.associate { ep ->
            ep.id.trim() to chapterDisplayLabel(ep.episodeNumber, ep.title)
        }
        return buildContinuityPreflightIssues(
            episodeLabelsById = episodeLabelsById,
            continuityWarnings = continuityWarnings
        )
    }

    private fun buildContinuityPreflightIssues(
        episodeLabelsById: Map<String, String>,
        continuityWarnings: List<Pair<String, String>>
    ): List<PreflightIssue> {
        if (continuityWarnings.isEmpty()) return emptyList()
        return continuityWarnings.mapNotNull { (rawTarget, rawDetail) ->
            val target = rawTarget.trim()
            val detail = rawDetail.trim()
            if (target.isEmpty() && detail.isEmpty()) return@mapNotNull null

            val resolvedEpisodeLabel = episodeLabelsById[target]
            val providerName = when {
                resolvedEpisodeLabel != null -> resolvedEpisodeLabel
                target.isNotEmpty() -> target
                else -> "跨章状态连续性"
            }
            val formattedDetail = when {
                resolvedEpisodeLabel != null && detail.isNotEmpty() ->
                    "[$resolvedEpisodeLabel] $detail"
                target.isNotEmpty() && detail.isNotEmpty() ->
                    "[$target] $detail"
                detail.isNotEmpty() -> detail
                else -> "检测到 [$providerName] 存在跨章状态连续性冲突"
            }
            PreflightCheckItem(
                stage = STAGE_CONTINUITY,
                providerName = providerName,
                status = PreflightStatus.WARN,
                detail = formattedDetail,
                actionHint = "请在连续性账本中核对角色服饰、伤势和道具状态，并在分格提示词中补充需要延续的细节。"
            )
        }
    }

    /**
     * 在本地检查章节分镜提示词长度。
     */
    fun checkPromptSafetyReadiness(
        shots: List<StoryboardShot>,
        maxPromptLength: Int = 800
    ): List<PreflightCheckItem> {
        if (shots.isEmpty()) return emptyList()
        val summary = PromptSafetyLintChecker.lintEpisodeShots(
            shots = shots,
            maxPromptLength = maxPromptLength
        )
        if (summary.riskyShotCount == 0) {
            return listOf(
                PreflightCheckItem(
                    stage = STAGE_PROMPT_SAFETY,
                    providerName = "提示词长度检查",
                    status = PreflightStatus.READY,
                    detail = summary.summaryText
                )
            )
        }

        val sampleShots = summary.reports
            .filter { !it.isSafe }
            .take(3)
            .joinToString("；") { report ->
                val terms = report.hits.take(2).joinToString("、") { it.matchedTerm }
                "格 #${report.shotIndex}（$terms）"
            }
        return listOf(
            PreflightCheckItem(
                stage = STAGE_PROMPT_SAFETY,
                providerName = "提示词长度检查",
                status = PreflightStatus.WARN,
                detail = "${summary.summaryText} 需检查的分格：$sampleShots",
                actionHint = "可按需手动缩短这些分格的超长提示词。"
            )
        )
    }

    private fun buildCircuitBreakerPreflightItems(
        circuitBreakerHealths: List<ProviderHealthStatus>
    ): List<PreflightCheckItem> {
        val failedProviders = circuitBreakerHealths.filter {
            it.consecutiveFailures > 0 || it.lastError.isNotBlank() || it.state != CircuitState.CLOSED
        }
        if (failedProviders.isEmpty()) return emptyList()
        return listOf(
            PreflightCheckItem(
                stage = STAGE_CIRCUIT,
                providerName = failedProviders.joinToString("、") { it.providerId.trim().ifBlank { "未知引擎" } },
                status = PreflightStatus.WARN,
                detail = failedProviders.joinToString("；") { health ->
                    val name = health.providerId.trim().ifBlank { "未知引擎" }
                    val lastError = health.lastError.trim().takeIf { it.isNotEmpty() }?.let { "，最近错误：$it" }.orEmpty()
                    "$name（连续失败 ${health.consecutiveFailures} 次$lastError）"
                },
                actionHint = "仅展示历史请求错误，可直接重试；请根据本次服务响应检查接口配置与账户状态。"
            )
        )
    }

    private suspend fun checkLlmStage(
        config: LlmModelConfig,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = config.providerLabel.ifBlank { "OpenAI 兼容编剧模型" }
        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()

        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_LLM,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "未填写 API Key，仅可使用本地漫画编剧引擎，不会自动调用云端模型",
                actionHint = "在「模型与密钥 → 导演与模型分工」填入总导演/编剧槽位 API Key 可启用云端漫画分格编剧"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_LLM,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请将编剧模型 Base URL 修正为以 http:// 或 https:// 开头的有效地址"
            )
        }
        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_LLM,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "已配置 Key 与接口地址（模型：${config.modelName.ifBlank { "默认" }}，已跳过远端探测）"
                ),
                baseUrl
            )
        }
        val protocolOverride = config.providerKindId.takeIf { it.isNotBlank() }?.let {
            runCatching { scriptChatProtocol(AgentProviderKind.valueOf(it)) }.getOrNull()
        }
        return applyPublicCleartextWarningIfNeeded(
            probeModelsEndpoint(
                stage = STAGE_LLM,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "编剧大模型",
                protocolOverride = protocolOverride
            ),
            baseUrl
        )
    }

    private suspend fun checkImageStage(
        config: ImageModelConfig,
        probeRemote: Boolean
    ): PreflightCheckItem {
        val providerName = config.providerType.displayName
        if (config.providerType == ImageProviderType.LOCAL_KEYFRAME) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "使用本地演练漫画画稿（免 Key）",
                actionHint = "切换 Seedream / 通义万相绘图并配置 Key，可生成高清角色/场景参考图与漫画分格"
            )
        }

        val apiKey = config.apiKey.trim()
        val baseUrl = config.baseUrl.trim()
        if (config.providerType == ImageProviderType.COMFYUI) {
            if (!isValidHttpUrl(baseUrl)) {
                return PreflightCheckItem(
                    stage = STAGE_IMAGE,
                    providerName = providerName,
                    status = PreflightStatus.ERROR,
                    detail = if (baseUrl.isBlank()) {
                        "ComfyUI Base URL 格式无效：未填写"
                    } else {
                        "ComfyUI Base URL 格式无效，请检查协议与地址格式"
                    },
                    actionHint = "请填写以 http:// 或 https:// 开头的 ComfyUI 服务地址（如 http://127.0.0.1:8188）"
                )
            }
            val parsedWorkflow = if (config.comfyUi.workflowJson.isNotBlank()) {
                val parsed = ComfyUiWorkflowBuilder.inspectWorkflow(config.comfyUi.workflowJson)
                if (parsed.isFailure) {
                    return PreflightCheckItem(
                        stage = STAGE_IMAGE,
                        providerName = providerName,
                        status = PreflightStatus.ERROR,
                        detail = "ComfyUI 工作流模板无效：${parsed.exceptionOrNull()?.message.orEmpty()}",
                        actionHint = "请在模型中心导出 API 格式工作流 JSON，或清空模板使用内置工作流"
                    )
                }
                parsed.getOrNull()
            } else {
                null
            }
            val workflowSummary = parsedWorkflow?.describe() ?: "内置 SDXL 默认工作流"
            val featureSummary = buildList {
                val loraCount = config.comfyUi.loras.count { it.enabled && it.name.isNotBlank() }
                if (loraCount > 0) add("LoRA×$loraCount")
                add("种子:${config.comfyUi.seedMode.label}")
                if (config.comfyUi.controlNet.enabled) {
                    val needsModel = config.comfyUi.controlNet.modelName.isBlank() &&
                        parsedWorkflow?.controlNetNodeId.isNullOrEmpty() &&
                        "controlnet_image" !in parsedWorkflow?.placeholders.orEmpty()
                    add(if (needsModel) "ControlNet(缺模型名)" else "ControlNet")
                }
                if (config.comfyUi.ipAdapter.enabled) add("IP-Adapter")
                if (config.comfyUi.hiresFix.enabled) {
                    val scale = config.comfyUi.hiresFix.scale
                    if (scale.isFinite() && scale > 1.01f) {
                        add("Hires ${"%.2f".format(java.util.Locale.US, scale.coerceIn(1.1f, 3.0f))}x")
                    } else {
                        add("Hires(倍率无效已忽略)")
                    }
                }
            }.joinToString(" · ")
            if (!probeRemote) {
                return applyPublicCleartextWarningIfNeeded(
                    PreflightCheckItem(
                        stage = STAGE_IMAGE,
                        providerName = providerName,
                        status = PreflightStatus.READY,
                        detail = "ComfyUI 配置完整（$workflowSummary；$featureSummary）"
                    ),
                    baseUrl
                )
            }
            val support = HttpAdapterSupport(probeClient)
            val probe = ComfyUiImageClient(support).probe(config)
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_IMAGE,
                    providerName = providerName,
                    status = if (probe.success) PreflightStatus.READY else PreflightStatus.ERROR,
                    latencyMs = probe.latencyMs,
                    detail = if (probe.success) "${probe.message}（$workflowSummary；$featureSummary）" else "ComfyUI 不可达：${probe.message}",
                    actionHint = if (probe.success) "" else "请确认 ComfyUI 已启动且手机/局域网可访问该地址与端口"
                ),
                baseUrl
            )
        }
        if (apiKey.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "已选择云端漫画绘图，但未配置 API Key",
                actionHint = "请在「模型与密钥 → 导演与模型分工」配置绘图槽位 API Key，或切换为本地演练画稿"
            )
        }
        if (!isValidHttpUrl(baseUrl)) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "绘图 Base URL 格式无效：${baseUrl.ifBlank { "未填写" }}",
                actionHint = "请填写以 http:// 或 https:// 开头的绘图 Base URL"
            )
        }
        if (config.providerType == ImageProviderType.DASHSCOPE_WANX_IMG) {
            val missingModel = config.modelName.isBlank()
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_IMAGE,
                    providerName = providerName,
                    status = if (missingModel) PreflightStatus.WARN else PreflightStatus.READY,
                    detail = if (missingModel) {
                        "通义万相异步绘图缺少模型名称，且未验证远端鉴权"
                    } else {
                        "通义万相异步绘图配置完整（模型：${config.modelName.trim()}；异步任务接口不支持 /models 探测，未验证远端鉴权）"
                    },
                    actionHint = if (missingModel) {
                        "请填写通义万相模型名称（如 wanx2.1-t2i-turbo）"
                    } else {
                        "可执行一次小尺寸试绘验证 API Key 与模型可用性"
                    }
                ),
                baseUrl
            )
        }
        if (!probeRemote) {
            return applyPublicCleartextWarningIfNeeded(
                PreflightCheckItem(
                    stage = STAGE_IMAGE,
                    providerName = providerName,
                    status = PreflightStatus.READY,
                    detail = "云端漫画绘图配置完整（模型：${config.modelName.ifBlank { "默认" }}，未验证远端鉴权）"
                ),
                baseUrl
            )
        }
        return applyPublicCleartextWarningIfNeeded(
            probeModelsEndpoint(
                stage = STAGE_IMAGE,
                providerName = providerName,
                baseUrl = baseUrl,
                apiKey = apiKey,
                keyHintTarget = "绘图"
            ),
            baseUrl
        )
    }

    private fun checkImageHostStage(
        config: ImageHostConfig,
    ): PreflightCheckItem {
        val providerName = config.mode.displayName

        if (config.mode == ImageHostMode.LITTERBOX_FREE) {
            val customUrl = config.uploadUrl.trim()
            if (customUrl.isNotBlank() && !isValidHttpUrl(customUrl)) {
                return PreflightCheckItem(
                    stage = STAGE_IMAGE_HOST,
                    providerName = providerName,
                    status = PreflightStatus.ERROR,
                    detail = "免配置图床自定义上传 URL 格式无效：$customUrl",
                    actionHint = "请清空自定义地址以使用默认图床，或填写以 http:// / https:// 开头的有效地址"
                )
            }
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.READY,
                detail = "已启用免配置免费临时图床 (24h)，支持本地角色/场景参考图、蒙版与漫画分格图公网直传（链接公网可访问，存在隐私风险）"
            )
        }

        val uploadUrl = config.uploadUrl.trim()
        if (uploadUrl.isBlank()) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.LOCAL_FALLBACK,
                detail = "图床上传地址未配置，本地参考图、蒙版与漫画分格图将跳过公网直传",
                actionHint = "如需为云端参考图绘制与蒙版编辑提供公网图片 URL，建议启用免配置免费临时图床 (24h) 或配置 OSS 预签名直传"
            )
        }

        if (!isValidHttpUrl(uploadUrl)) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "图床上传 URL 格式无效：$uploadUrl",
                actionHint = "请填写以 http:// 或 https:// 开头的有效上传 URL，或切换为免配置免费临时图床 (24h)"
            )
        }

        if (config.mode == ImageHostMode.PRESIGNED_PUT &&
            config.publicUrlOverride.isNotBlank() &&
            !isValidHttpUrl(config.publicUrlOverride)
        ) {
            return PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                detail = "图床公网访问 URL 覆盖项格式无效",
                actionHint = "请修正公网访问 URL（http:// 或 https:// 开头），或留空由系统自动去参"
            )
        }

        if (config.mode == ImageHostMode.CUSTOM_MULTIPART) {
            val path = config.responseUrlJsonPath.trim()
            val pathIssue = when {
                path.isBlank() -> "未填写响应 URL 提取路径（responseUrlJsonPath），上传后将回退默认 data.url"
                path.contains(' ') || path.startsWith('.') || path.endsWith('.') || path.contains("..") ->
                    "响应 URL 提取路径格式可疑：$path"
                else -> null
            }
            val authIssue = if (config.apiKey.isNotBlank() && config.authHeaderName.isBlank()) {
                "已填写图床 API Key 但鉴权头名称为空，上传将不带鉴权头"
            } else {
                null
            }
            val warning = listOfNotNull(pathIssue, authIssue).joinToString("；")
            if (warning.isNotEmpty()) {
                return applyPublicCleartextWarningIfNeeded(
                    PreflightCheckItem(
                        stage = STAGE_IMAGE_HOST,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        detail = "图床配置存在潜在问题：$warning",
                        actionHint = "请检查自定义图床的响应 JSON 路径与鉴权头配置"
                    ),
                    uploadUrl
                )
            }
        }

        return applyPublicCleartextWarningIfNeeded(
            PreflightCheckItem(
                stage = STAGE_IMAGE_HOST,
                providerName = providerName,
                status = PreflightStatus.READY,
                detail = "图床上传网关已就绪（${config.mode.displayName}）"
            ),
            uploadUrl
        )
    }

    private fun modelsProbeUrl(baseUrl: String, protocol: ScriptChatProtocol): String {
        val normalizedBase = baseUrl.trim().trimEnd('/').let { trimmed ->
            when {
                trimmed.endsWith("/chat/completions", ignoreCase = true) ->
                    trimmed.dropLast("/chat/completions".length).trimEnd('/')
                trimmed.endsWith("/images/generations", ignoreCase = true) ->
                    trimmed.dropLast("/images/generations".length).trimEnd('/')
                protocol == ScriptChatProtocol.ANTHROPIC -> when {
                    trimmed.endsWith("/v1/messages", ignoreCase = true) ->
                        trimmed.dropLast("/v1/messages".length).trimEnd('/')
                    trimmed.endsWith("/messages", ignoreCase = true) ->
                        trimmed.dropLast("/messages".length).trimEnd('/')
                    else -> trimmed
                }
                protocol == ScriptChatProtocol.GEMINI -> {
                    val modelsMarker = trimmed.indexOf("/models/", ignoreCase = true)
                    when {
                        modelsMarker >= 0 -> trimmed.substring(0, modelsMarker).trimEnd('/')
                        trimmed.endsWith(":generateContent", ignoreCase = true) ->
                            trimmed.substringBefore(":generateContent").trimEnd('/')
                        else -> trimmed
                    }
                }
                else -> trimmed
            }
        }
        return when (protocol) {
            ScriptChatProtocol.OPENAI -> "$normalizedBase/models"
            ScriptChatProtocol.ANTHROPIC ->
                if (normalizedBase.endsWith("/v1", ignoreCase = true)) "$normalizedBase/models"
                else "$normalizedBase/v1/models"
            ScriptChatProtocol.GEMINI ->
                if (normalizedBase.endsWith("/v1beta", ignoreCase = true) ||
                    normalizedBase.endsWith("/v1", ignoreCase = true)
                ) {
                    "$normalizedBase/models"
                } else {
                    "$normalizedBase/v1beta/models"
                }
        }
    }

    private suspend fun probeModelsEndpoint(
        stage: String,
        providerName: String,
        baseUrl: String,
        apiKey: String,
        keyHintTarget: String,
        protocolOverride: ScriptChatProtocol? = null
    ): PreflightCheckItem = withContext(Dispatchers.IO) {
        val inferredKind = confidentProviderKindFromUrl(baseUrl)
        val protocol = protocolOverride ?: scriptChatProtocol(inferredKind ?: AgentProviderKind.OPENAI_COMPATIBLE)
        val probeUrl = modelsProbeUrl(baseUrl, protocol)
        val startMs = System.currentTimeMillis()
        if (!coroutineContext.isActive) {
            throw CancellationException("Preflight probe cancelled")
        }
        var cancelHandle: DisposableHandle? = null
        val result = try {
            val requestBuilder = Request.Builder()
                .url(probeUrl)
                .get()
            scriptProviderAuthHeaders(protocol, apiKey).forEach { (name, value) ->
                requestBuilder.header(name, value)
            }
            val request = requestBuilder.build()

            val call = probeClient.newCall(request)
            cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) {
                    call.cancel()
                }
            }

            Result.success(call.execute().use { response ->
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                val code = response.code
                when {
                    code in 200..299 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.READY,
                        latencyMs = latency,
                        detail = "接口连通正常（HTTP $code，${latency}ms）"
                    )
                    code == 401 || code == 403 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.ERROR,
                        latencyMs = latency,
                        detail = "鉴权失败（HTTP $code）",
                        actionHint = "请检查${keyHintTarget} API Key 是否填写正确、有效或已欠费"
                    )
                    code == 404 || code == 405 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        latencyMs = latency,
                        detail = "接口可达但鉴权与模型列表未验证（HTTP $code，服务端未开放 /models，${latency}ms）",
                        actionHint = "请确认${keyHintTarget} Base URL 与 API Key 有效，可通过实际生成测试验证"
                    )
                    code == 429 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        latencyMs = latency,
                        detail = "接口可达但触发限流（HTTP 429，${latency}ms）",
                        actionHint = "当前账号触发频率限制，建议稍后重试或降低批量生成并发"
                    )
                    code in 500..599 -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.ERROR,
                        latencyMs = latency,
                        detail = "远端服务异常（HTTP $code，${latency}ms）",
                        actionHint = "服务端暂不可用，请稍后重试或切换备用模型"
                    )
                    else -> PreflightCheckItem(
                        stage = stage,
                        providerName = providerName,
                        status = PreflightStatus.WARN,
                        latencyMs = latency,
                        detail = "接口可达但返回非常规状态（HTTP $code，${latency}ms）",
                        actionHint = "请确认${keyHintTarget} Base URL 路径与服务商文档一致"
                    )
                }
            })
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Preflight probe cancelled", e)
            }
            Result.failure(e)
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            cancelHandle?.dispose()
        }

        result.getOrElse { throwable ->
            if (throwable is CancellationException) {
                throw throwable
            }
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            val (detail, hint) = describeNetworkError(throwable)
            PreflightCheckItem(
                stage = stage,
                providerName = providerName,
                status = PreflightStatus.ERROR,
                latencyMs = latency,
                detail = SecretRedactor.redactKnown(detail, apiKey),
                actionHint = hint
            )
        }
    }

    private fun describeNetworkError(throwable: Throwable): Pair<String, String> = when (throwable) {
        is SocketTimeoutException ->
            "探测超时（超过 ${PROBE_TIMEOUT_SECONDS}s）" to "请检查当前网络延迟、代理设置或服务端响应状态"
        is UnknownHostException ->
            "域名无法解析" to "请检查 Base URL 域名拼写以及设备网络连接"
        is ConnectException ->
            "无法连接目标服务器" to "请确认服务端地址端口可达或代理配置正确"
        is SSLException ->
            "HTTPS 证书校验失败" to "请检查设备系统时间或服务端 TLS 证书配置"
        is UnknownServiceException ->
            "明文 HTTP 被网络安全策略拦截：${throwable.message.orEmpty()}" to
                "公网服务请改用 https://；局域网/本机自建服务请使用 localhost、.local 或私网 IP（如 192.168.x.x / 10.x.x.x）"
        is IllegalArgumentException ->
            "请求地址或鉴权头格式非法" to "请检查 Base URL 是否以 http:// 或 https:// 开头且不含非法字符"
        else ->
            "网络探测失败：${throwable.message ?: throwable.javaClass.simpleName}" to "请检查网络连接、Base URL 与 API Key 配置"
    }

    private fun computeOverallScore(
        llmItem: PreflightCheckItem,
        imageItem: PreflightCheckItem,
        imageHostItem: PreflightCheckItem,
        promptSafetyItems: List<PreflightCheckItem> = emptyList(),
        slotItems: List<PreflightCheckItem>,
        circuitBreakerItems: List<PreflightCheckItem> = emptyList()
    ): Int {
        fun stageScore(item: PreflightCheckItem, weight: Int, isOptional: Boolean = false): Int {
            return when (item.status) {
                PreflightStatus.READY -> weight
                PreflightStatus.LOCAL_FALLBACK -> if (isOptional) (weight * 4) / 5 else (weight * 65) / 100
                PreflightStatus.WARN -> weight / 2
                PreflightStatus.ERROR -> 0
            }
        }

        val promptSafetyPenalty = when {
            promptSafetyItems.any { it.stage == STAGE_PROMPT_SAFETY && it.status == PreflightStatus.WARN } ->
                PROMPT_SAFETY_WARN_PENALTY
            else -> 0
        }
        val circuitBreakerPenalty = when {
            circuitBreakerItems.any { it.status == PreflightStatus.ERROR } ->
                CIRCUIT_BREAKER_ERROR_PENALTY
            circuitBreakerItems.any { it.status == PreflightStatus.WARN } ->
                CIRCUIT_BREAKER_WARN_PENALTY
            else -> 0
        }

        val modelWeight = if (slotItems.isEmpty()) 40 else 30
        val total = slotItems.sumOf { stageScore(it, weight = 10) } +
            stageScore(llmItem, weight = modelWeight) +
            stageScore(imageItem, weight = modelWeight) +
            stageScore(imageHostItem, weight = 20, isOptional = true) -
            promptSafetyPenalty -
            circuitBreakerPenalty

        return total.coerceIn(0, 100)
    }

    private fun buildSummary(
        items: List<PreflightCheckItem>,
        readyForCloudProduction: Boolean
    ): String {
        val errorCount = items.count { it.status == PreflightStatus.ERROR }
        val warnCount = items.count { it.status == PreflightStatus.WARN }
        val readyCount = items.count { it.status == PreflightStatus.READY }

        return when {
            errorCount > 0 ->
                "发现 $errorCount 项阻塞错误（$readyCount/${items.size} 已就绪），请先按修复建议处理后再批量绘制漫画"
            readyForCloudProduction && warnCount == 0 ->
                "云端全链路已就绪（$readyCount/${items.size} 云端可用），可直接开启批量绘制漫画"
            readyForCloudProduction ->
                "云端主链路可用，但有 $warnCount 项优化警告，建议补齐以防批量绘制漫画异常"
            else ->
                "云端制作尚未就绪，请核对编剧和绘图模型配置。如需离线绘图，可选择「本地演练画稿」。"
        }
    }

    private fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isBlank() || trimmed.any { it.isWhitespace() }) return false
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return (parsed.scheme.equals("http", ignoreCase = true) ||
            parsed.scheme.equals("https", ignoreCase = true)) &&
            parsed.host.isNotBlank()
    }

    internal fun isPublicCleartextHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (!parsed.scheme.equals("http", ignoreCase = true)) return false
        val host = parsed.host.trim().lowercase(java.util.Locale.ROOT)
        return host !in setOf("localhost", "127.0.0.1", "10.0.2.2")
    }

    private fun applyPublicCleartextWarningIfNeeded(
        item: PreflightCheckItem,
        url: String
    ): PreflightCheckItem {
        if (item.status == PreflightStatus.ERROR || !isPublicCleartextHttpUrl(url)) {
            return item
        }
        val warning = "当前使用公网明文 http:// 地址，传输内容未经 TLS 加密"
        val hint = "如服务支持，可使用 https:// 加密传输"
        return item.copy(
            status = PreflightStatus.WARN,
            detail = if (item.detail.isNotBlank()) "${item.detail}；$warning" else warning,
            actionHint = if (item.actionHint.isNotBlank()) "${item.actionHint}；$hint" else hint
        )
    }

    companion object {
        private const val PROBE_TIMEOUT_SECONDS = 5L
        private const val MIN_STORY_BIBLE_CHARS = 20
        private const val PROMPT_SAFETY_WARN_PENALTY = 5
        private const val CIRCUIT_BREAKER_WARN_PENALTY = 5
        private const val CIRCUIT_BREAKER_ERROR_PENALTY = 15

        const val STAGE_LLM = "编剧大模型"
        const val STAGE_IMAGE = "漫画绘图/参考图"
        const val STAGE_CIRCUIT = "模型服务健康"
        const val STAGE_IMAGE_HOST = "图床外链"

        const val STAGE_LONGFORM_ASPECT = "漫画画幅"
        const val STAGE_LONGFORM_STORY_BIBLE = "全书设定圣经"
        const val STAGE_LONGFORM_FAITHFUL_LLM = "忠实拆章编剧"
        const val STAGE_CONTINUITY = "跨章连续性预警"
        const val STAGE_PROMPT_SAFETY = "提示词长度检查"

        private val sharedPreflightClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .callTimeout(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
        }

        private fun defaultPreflightClient(): OkHttpClient = sharedPreflightClient
    }
}
