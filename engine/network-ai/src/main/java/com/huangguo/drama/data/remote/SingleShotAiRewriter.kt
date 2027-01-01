package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.anthropicMessagesEndpoint
import com.huangguo.drama.agent.extractScriptResponseText
import com.huangguo.drama.agent.geminiGenerateContentEndpoint
import com.huangguo.drama.agent.geminiStreamGenerateContentEndpoint
import com.huangguo.drama.agent.inferLlmProviderKind
import com.huangguo.drama.agent.putOpenAiGenerationOptions
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.toScriptProtocolBody
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.domain.model.ShotScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.ImageModelFamily
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * 单镜 AI 改写预设方向。
 */
enum class ShotRewritePreset(val label: String, val instruction: String) {
    PANEL_COMPOSITION(
        label = "强化单格构图",
        instruction = "根据画幅安排前后景和人物位置，用光影引导阅读视线，突出这一格的关键动作与表情。"
    ),
    TIGHTEN_DIALOGUE(
        label = "精简台词节奏",
        instruction = "压缩冗余口水话，提炼短促有力的潜台词与金句节奏，让台词与画面情绪精准咬合。"
    ),
    EMOTIONAL_CLOSEUP(
        label = "增强特写情绪",
        instruction = "放大人物微表情、眼神变化与肢体细节动作（如指节发白、喉结滚动、呼吸停顿），强化情绪爆发力。"
    ),
    FAITHFUL_DETAIL(
        label = "补充原著细节",
        instruction = "在忠实于原剧情脉络与人物设定的前提下，补足环境陈设、道具伏笔与符合角色性格的细节刻画。"
    ),
    TOPTOON_TENSION(
        label = "顶通暧昧张力",
        instruction = "强化韩漫顶通厚涂光影（暗房暖边光/柔光微红）、眼神拉丝、呼吸停顿与指尖/衣领局部特写，把台词压缩为短促有气口的低语。"
    ),
    DUAL_WHISPER_SPLIT(
        label = "拆双人气音气泡",
        instruction = "将双人贴近互动拆为主对白（dialogue）+ 另一人的贴耳打断/低语追加气泡（extraBubbles，标注 speaker 与 style），并提取独立感官拟声词写入 sfxText。"
    ),
    TSUNDERE_SUBTEXT_SPLIT(
        label = "口是心非反差",
        instruction = "打造顶通经典的表里反差：将表面台词（dialogue）压缩为强撑冷淡、欲言又止或带气音省略号停顿的短句，同时在 innerMonologue 写出截然相反的真实动摇、羞耻或渴望，并补充克制的眼神/咬唇微表情细节与轻声拟声词（sfxText）。"
    ),
    CUSTOM(
        label = "自定义指令",
        instruction = "严格按照用户提供的自定义改写要求进行单镜润色与重构。"
    )
}

/**
 * 单镜上下文信息（含前后相邻分镜用于连戏衔接）。
 */
data class ShotRewriteContext(
    val projectTitle: String,
    val episodeTitle: String,
    val previousShot: StoryboardShot?,
    val currentShot: StoryboardShot,
    val nextShot: StoryboardShot?,
    val characterNotes: String = "",
    val aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
    val visualStyle: String = "",
    val relationshipContext: String = "",
    val characterVoiceContext: String = "",
    val sceneAnchorHint: String = "",
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = "",
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val tensionArcGuidance: String = "",
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val targetModelFamily: ImageModelFamily = ImageModelFamily.AUTO
)

/**
 * 单镜 AI 改写建议方案。
 */
data class ShotRewriteProposal(
    val visualPrompt: String,
    val dialogue: String,
    val rationale: String,
    val narration: String = "",
    val innerMonologue: String = "",
    val sfxText: String = "",
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = "",
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO
)

/**
 * 单拍扩写为 3～5 格慢动作微镜头时的单格提案。
 */
data class SlowMotionBeatItem(
    val scale: ShotScale = ShotScale.CU,
    val visualPrompt: String,
    val dialogue: String = "",
    val narration: String = "",
    val innerMonologue: String = "",
    val emotionMood: String = "",
    val cameraAngle: ShotCameraAngle = ShotCameraAngle.EYE_LEVEL,
    val panelRhythm: WebtoonPanelRhythm = WebtoonPanelRhythm.STANDARD,
    val twoShotStaging: TwoShotStaging = TwoShotStaging.NONE,
    val wardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
    val bubbleStyle: WebtoonBubbleStyle = WebtoonBubbleStyle.STANDARD,
    val sfxText: String = "",
    val povMode: ShotPovMode = ShotPovMode.NONE,
    val microExpression: WebtoonMicroExpression = WebtoonMicroExpression.NONE,
    val detailInsertFocus: DetailInsertFocus = DetailInsertFocus.NONE,
    val spatialAnchor: TwoShotSpatialAnchor = TwoShotSpatialAnchor.AUTO,
    val heightContrast: TwoShotHeightContrast = TwoShotHeightContrast.AUTO,
    val actionBeat: WebtoonActionBeat = WebtoonActionBeat.NONE,
    val eyeLine: WebtoonEyeLine = WebtoonEyeLine.NONE,
    val poseTemplateTag: String = "",
    val compositeLayout: WebtoonCompositeLayout = WebtoonCompositeLayout.NONE,
    val gutterTransition: WebtoonGutterTransition = WebtoonGutterTransition.DEFAULT,
    val extraBubbles: List<WebtoonExtraBubble> = emptyList(),
    val lightingPreset: WebtoonLightingPreset = WebtoonLightingPreset.AUTO,
    val dominantCharacterId: String = ""
)

data class SlowMotionExpansionProposal(
    val beats: List<SlowMotionBeatItem>,
    val rationale: String
)

/**
 * P1-2 单镜上下文感知 AI 改写器。
 * 复用项目现有 [HttpAdapterSupport] / OkHttp / kotlinx.serialization.json 管线。
 */
class SingleShotAiRewriter(
    private val support: HttpAdapterSupport = HttpAdapterSupport(defaultHttpClient()),
    private val circuitBreaker: ProviderCircuitBreaker? = ProviderCircuitBreaker.shared
) {
    var defaultBudgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null

    internal fun estimateRewriteCostCny(payloadChars: Int): Double =
        ((payloadChars.coerceAtLeast(0) / 1000.0) * 0.015).coerceAtLeast(0.02)
    fun buildRewritePrompt(
        context: ShotRewriteContext,
        preset: ShotRewritePreset,
        customInstruction: String = "",
        targetModelName: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null
    ): String = Companion.buildRewritePrompt(
        context = context,
        preset = preset,
        customInstruction = customInstruction,
        targetModelName = targetModelName,
        cloudSafetyTier = cloudSafetyTier
    )

    fun parseRewriteResponse(
        rawContent: String,
        fallbackShot: StoryboardShot,
        fallbackContext: ShotRewriteContext? = null,
        targetModelName: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null
    ): Result<ShotRewriteProposal> = Companion.parseRewriteResponse(
        rawContent = rawContent,
        fallbackShot = fallbackShot,
        fallbackContext = fallbackContext,
        targetModelName = targetModelName,
        cloudSafetyTier = cloudSafetyTier
    )

    suspend fun rewriteShot(
        config: LlmModelConfig,
        context: ShotRewriteContext,
        preset: ShotRewritePreset,
        customInstruction: String = "",
        targetModelName: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): Result<ShotRewriteProposal> {
        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return Result.failure(
                IllegalStateException("未配置编剧大模型 API Key 或接口地址，请先在模型设置中完成配置后再使用单镜 AI 改写。")
            )
        }

        return try {
            val model = config.modelName.ifBlank { DEFAULT_MODEL_NAME }
            val execution = currentCoroutineContext()[AgentExecutionConfig]
            val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
            val protocol = scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
            val endpoint = when (protocol) {
                ScriptChatProtocol.OPENAI -> {
                    val base = support.normalizeBaseUrl(config.baseUrl)
                    if (base.endsWith("/chat/completions", ignoreCase = true)) base else "$base/chat/completions"
                }
                ScriptChatProtocol.ANTHROPIC -> anthropicMessagesEndpoint(config.baseUrl)
                ScriptChatProtocol.GEMINI -> geminiGenerateContentEndpoint(config.baseUrl, model)
            }

            val userPrompt = buildRewritePrompt(
                context = context,
                preset = preset,
                customInstruction = customInstruction,
                targetModelName = targetModelName,
                cloudSafetyTier = cloudSafetyTier
            )

            val openAiBody = buildJsonObject {
                put("model", model)
                if (profile != null) {
                    putOpenAiGenerationOptions(profile)
                } else {
                    put("temperature", config.temperature.toDouble().coerceIn(0.0, 1.5))
                    put("max_tokens", DEFAULT_MAX_TOKENS)
                }
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", SYSTEM_PROMPT)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }.toString()
            val body = if (protocol == ScriptChatProtocol.OPENAI) {
                openAiBody
            } else {
                val parsed = JsonPathExtractor.parseOrNull(openAiBody) as? JsonObject
                    ?: throw AdapterException(0, "单镜改写请求体无法解析为 JSON 对象，已拒绝按错误协议发送")
                parsed.toScriptProtocolBody(protocol, profile).toString()
            }

            val estimate = estimateRewriteCostCny(body.length)
            (budgetGate ?: defaultBudgetGate)?.invoke(estimate, "单镜AI改写($model)")
            val headers = scriptProviderAuthHeaders(protocol, config.apiKey)
            val providerId = config.providerLabel.ifBlank { model }
            val rpmBucket = profile?.id?.trim()?.ifEmpty { providerId } ?: providerId
            val rpmLimit = profile?.rpmLimit ?: 0
            val timeoutSec = profile?.timeoutSec ?: config.timeoutSec
            val doPost: suspend () -> HttpCallResult = {
                if (rpmLimit > 0) {
                    ProviderRpmLimiter.shared.acquire(rpmBucket, rpmLimit)
                }
                val submission = currentCoroutineContext()[ModelSubmission]
                try {
                    val targetEndpoint = if (protocol == ScriptChatProtocol.GEMINI) {
                        geminiStreamGenerateContentEndpoint(endpoint, model)
                    } else endpoint
                    val response = support.postJsonSseAssembled(targetEndpoint, body, headers, protocol, timeoutSec)
                    if (submission?.unresolved == true && response.code !in 200..299) {
                        checkScriptResponse(response, protocol)
                        throw BudgetExceededException("HTTP ${response.code}，单镜改写费用待核实，已停止自动重试")
                    }
                    response
                } catch (error: java.io.IOException) {
                    if (error is java.net.ConnectException || error is java.net.UnknownHostException ||
                        error is java.net.NoRouteToHostException) {
                        submission?.connectionFailedBeforeSend()
                    } else if (submission?.unresolved == true) {
                        throw BudgetExceededException("单镜改写请求中断，费用待核实，已停止自动重试：${error.message}")
                    }
                    throw error
                }
            }
            val send: suspend () -> HttpCallResult = {
                circuitBreaker.withProviderRequest(providerId, support) {
                    var resp = doPost()
                    var attempt = 0
                    while ((resp.code == 429 || resp.code == 503) && attempt < REWRITE_MAX_RETRIES) {
                        checkScriptResponse(resp, protocol)
                        val submission = currentCoroutineContext()[ModelSubmission]
                        // An unresolved submission may already have been charged upstream; never replay it.
                        if (submission?.unresolved == true) break
                        val delayMs = rewriteBackoffDelayMs(attempt, resp.retryAfterMs)
                        submission?.prepareRetry()
                        delay(delayMs)
                        attempt++
                        resp = doPost()
                    }
                    resp
                }
            }
            val budget = currentCoroutineContext()[ScriptRequestBudget]
            val resp = if (budget == null) send() else budget.post(estimate, model, body, send)
            checkScriptResponse(resp, protocol)
            if (!resp.isSuccessful) {
                return Result.failure(
                    AdapterException(resp.code, support.extractErrorMessage(resp), SecretRedactor.redactKnown(resp.body, config.apiKey))
                )
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: return Result.failure(
                    AdapterException(resp.code, "LLM 返回非 JSON 对象响应", SecretRedactor.redactKnown(resp.body, config.apiKey))
                )

            val content = extractScriptResponseText(respJson, protocol)
            if (content.isBlank()) {
                return Result.failure(
                    AdapterException(resp.code, "LLM 返回空文本内容", SecretRedactor.redactKnown(resp.body, config.apiKey))
                )
            }

            parseRewriteResponse(
                rawContent = content,
                fallbackShot = context.currentShot,
                fallbackContext = context,
                targetModelName = targetModelName,
                cloudSafetyTier = cloudSafetyTier
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            Result.failure(be)
        } catch (ae: AdapterException) {
            Result.failure(ae)
        } catch (err: Exception) {
            val safeMsg = SecretRedactor.redactKnown(err.message ?: err.javaClass.simpleName, config.apiKey)
            Result.failure(
                IllegalStateException("单镜 AI 改写请求失败（离线或网络异常）：$safeMsg")
            )
        }
    }

    suspend fun expandShotToSlowMotionBeats(
        config: LlmModelConfig,
        context: ShotRewriteContext,
        beatCount: Int = 4,
        customInstruction: String = "",
        targetModelName: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): Result<SlowMotionExpansionProposal> {
        val safeCount = beatCount.coerceIn(3, 5)
        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return Result.success(
                buildLocalSlowMotionFallback(
                    shot = context.currentShot,
                    beatCount = safeCount,
                    initialWardrobeState = context.wardrobeState,
                    targetModelName = targetModelName,
                    cloudSafetyTier = cloudSafetyTier,
                    targetModelFamily = context.targetModelFamily
                )
            )
        }
        return try {
            val model = config.modelName.ifBlank { DEFAULT_MODEL_NAME }
            val execution = currentCoroutineContext()[AgentExecutionConfig]
            val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
            val protocol = scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
            val endpoint = when (protocol) {
                ScriptChatProtocol.OPENAI -> {
                    val base = support.normalizeBaseUrl(config.baseUrl)
                    if (base.endsWith("/chat/completions", ignoreCase = true)) base else "$base/chat/completions"
                }
                ScriptChatProtocol.ANTHROPIC -> anthropicMessagesEndpoint(config.baseUrl)
                ScriptChatProtocol.GEMINI -> geminiGenerateContentEndpoint(config.baseUrl, model)
            }
            val userPrompt = buildSlowMotionExpandPrompt(
                context = context,
                beatCount = safeCount,
                customInstruction = customInstruction,
                targetModelName = targetModelName,
                cloudSafetyTier = cloudSafetyTier
            )
            val openAiBody = buildJsonObject {
                put("model", model)
                if (profile != null) {
                    putOpenAiGenerationOptions(profile)
                } else {
                    put("temperature", config.temperature.toDouble().coerceIn(0.0, 1.5))
                    put("max_tokens", 3072)
                }
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", SLOW_MOTION_SYSTEM_PROMPT)
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }.toString()
            val body = if (protocol == ScriptChatProtocol.OPENAI) {
                openAiBody
            } else {
                val parsed = JsonPathExtractor.parseOrNull(openAiBody) as? JsonObject
                    ?: throw AdapterException(0, "慢动作扩镜请求体无法解析为 JSON 对象")
                parsed.toScriptProtocolBody(protocol, profile).toString()
            }
            val estimate = estimateRewriteCostCny(body.length)
            (budgetGate ?: defaultBudgetGate)?.invoke(estimate, "单拍慢动作扩镜($model)")
            val headers = scriptProviderAuthHeaders(protocol, config.apiKey)
            val providerId = config.providerLabel.ifBlank { model }
            val rpmBucket = profile?.id?.trim()?.ifEmpty { providerId } ?: providerId
            val rpmLimit = profile?.rpmLimit ?: 0
            val timeoutSec = profile?.timeoutSec ?: config.timeoutSec
            val doPost: suspend () -> HttpCallResult = {
                if (rpmLimit > 0) ProviderRpmLimiter.shared.acquire(rpmBucket, rpmLimit)
                val submission = currentCoroutineContext()[ModelSubmission]
                try {
                    val targetEndpoint = if (protocol == ScriptChatProtocol.GEMINI) {
                        geminiStreamGenerateContentEndpoint(endpoint, model)
                    } else endpoint
                    val response = support.postJsonSseAssembled(targetEndpoint, body, headers, protocol, timeoutSec)
                    if (submission?.unresolved == true && response.code !in 200..299) {
                        checkScriptResponse(response, protocol)
                        throw BudgetExceededException("HTTP ${response.code}，慢动作扩镜费用待核实，已停止自动重试")
                    }
                    response
                } catch (error: java.io.IOException) {
                    if (error is java.net.ConnectException || error is java.net.UnknownHostException ||
                        error is java.net.NoRouteToHostException
                    ) {
                        submission?.connectionFailedBeforeSend()
                    } else if (submission?.unresolved == true) {
                        throw BudgetExceededException("慢动作扩镜请求中断，费用待核实，已停止自动重试：${error.message}")
                    }
                    throw error
                }
            }
            val send: suspend () -> HttpCallResult = {
                circuitBreaker.withProviderRequest(providerId, support) {
                    var resp = doPost()
                    var attempt = 0
                    while ((resp.code == 429 || resp.code == 503) && attempt < REWRITE_MAX_RETRIES) {
                        checkScriptResponse(resp, protocol)
                        val submission = currentCoroutineContext()[ModelSubmission]
                        if (submission?.unresolved == true) break
                        val delayMs = rewriteBackoffDelayMs(attempt, resp.retryAfterMs)
                        submission?.prepareRetry()
                        delay(delayMs)
                        attempt++
                        resp = doPost()
                    }
                    resp
                }
            }
            val budget = currentCoroutineContext()[ScriptRequestBudget]
            val resp = if (budget == null) send() else budget.post(estimate, model, body, send)
            checkScriptResponse(resp, protocol)
            if (!resp.isSuccessful) {
                return Result.failure(
                    AdapterException(resp.code, support.extractErrorMessage(resp), SecretRedactor.redactKnown(resp.body, config.apiKey))
                )
            }
            val respJson = resp.parsedJson as? JsonObject
                ?: return Result.failure(AdapterException(resp.code, "LLM 返回非 JSON 对象响应"))
            val content = extractScriptResponseText(respJson, protocol)
            if (content.isBlank()) {
                return Result.failure(
                    AdapterException(resp.code, "LLM 返回空文本内容", SecretRedactor.redactKnown(resp.body, config.apiKey))
                )
            }
            parseSlowMotionExpansionResponse(
                rawContent = content,
                fallbackShot = context.currentShot,
                targetBeatCount = safeCount,
                fallbackContext = context,
                targetModelName = targetModelName,
                cloudSafetyTier = cloudSafetyTier
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            Result.failure(be)
        } catch (ae: AdapterException) {
            Result.failure(ae)
        } catch (err: Exception) {
            val safeMsg = SecretRedactor.redactKnown(err.message ?: err.javaClass.simpleName, config.apiKey)
            Result.failure(IllegalStateException("慢动作扩镜请求失败：$safeMsg"))
        }
    }

    private fun rewriteBackoffDelayMs(attempt: Int, retryAfterMs: Long?): Long {
        val retryAfter = retryAfterMs?.takeIf { it > 0 }
        if (retryAfter != null) return retryAfter.coerceAtMost(REWRITE_MAX_BACKOFF_MS)
        val exponential = REWRITE_BASE_BACKOFF_MS * (1L shl attempt)
        return (exponential + Random.nextLong(100, 450)).coerceAtMost(REWRITE_MAX_BACKOFF_MS)
    }

    companion object {
        private const val DEFAULT_MODEL_NAME = "deepseek-chat"
        private const val DEFAULT_MAX_TOKENS = 2048
        private const val REWRITE_MAX_RETRIES = 2
        private const val REWRITE_BASE_BACKOFF_MS = 800L
        private const val REWRITE_MAX_BACKOFF_MS = 20_000L
        private const val DEFAULT_RATIONALE = "已结合前后镜上下文完成单格画面与台词优化。"

        @OptIn(ExperimentalSerializationApi::class)
        private val lenientJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
            allowTrailingComma = true
            explicitNulls = false
        }

        private val SYSTEM_PROMPT = """
            你是一位擅长漫画分镜和对白设计的编剧。
            任务：在不破坏前后相邻分镜连戏关系（视线轴线、场景连续性、人物情绪递进与台词承接）的前提下，对指定单个分镜进行精准改写优化。
            要求：
            1. 严格保持与上一镜、下一镜的视觉与剧情连贯；
            2. 遵循作品画幅与画风，用一个静态画面表现关键动作、表情和空间关系；
            3. 必须严格只返回纯 JSON 对象，不要包含额外解释文本，格式如下：
            {
              "visualPrompt": "优化后的详细画面描述（含构图、光影、人物动作与微表情）",
              "dialogue": "优化后的角色台词（若原镜无台词且无需新增可留空）",
              "narration": "优化后的客观旁白（可选，无改动可省略）",
              "innerMonologue": "角色内心独白/心理活动（可选，独立于客观旁白）",
              "sfxText": "独立感官拟声词如 扑通|轻喘…（可选，无则留空）",
              "extraBubbles": [{"speaker": "另一说话人", "text": "打断/低语短句", "style": "WHISPER_FLOATING"}],
              "microExpression": "NONE|RESTRAINED_BLUSH|WATERY_UNFOCUSED|BITING_LIP_TENSE|SWEAT_FLUSHED_BREATH|AFTERGLOW_SOFT（可选，不改可省略）",
              "detailInsertFocus": "NONE|HANDS_WRIST_GRIP|NECK_COLLARBONE|WAIST_FABRIC_DRAPE|SHOES_FLOOR_PROPS（可选，不改可省略）",
              "spatialAnchor": "AUTO|DOMINANT_TOP_RECEPTIVE_BOTTOM|DOMINANT_LEFT_RECEPTIVE_RIGHT|DOMINANT_RIGHT_RECEPTIVE_LEFT|DOMINANT_BACK_RECEPTIVE_FRONT（可选，不改可省略）",
              "heightContrast": "AUTO|TALL_DOMINANT_PETITE_RECEPTIVE|MODERATE_CONTRAST|EQUAL_EYE_LEVEL（可选，不改可省略）",
              "wardrobeState": "NEAT|SLIGHTLY_LOOSE|DISHEVELED_FLUSHED|HEAVY_TENSION|OUTERWEAR_REMOVED|INNERWEAR_HALF_OFF|FULLY_UNDRESSED_DRAPED|FULLY_UNDRESSED（可选，不改可省略）",
              "povMode": "NONE|FIRST_PERSON_SUBJECTIVE|OVER_SHOULDER_INTIMATE|THIRD_PERSON_OBSERVER（可选，不改可省略）",
              "actionBeat": "NONE|ANTICIPATION|CONTACT|PEAK|AFTERGLOW（可选，不改可省略）",
              "eyeLine": "NONE|LOOKING_LEFT|LOOKING_RIGHT|LOOKING_UP|LOOKING_DOWN|EYE_CONTACT_LOCKED|AVERTED_SHY（可选，不改可省略）",
              "poseTemplateTag": "姿势构图锚点标签（可选，不改可省略）",
              "compositeLayout": "NONE|INSET_BOTTOM_RIGHT|INSET_BOTTOM_LEFT|SPLIT_VERTICAL_LR|DIAGONAL_SPLIT_LR（可选，不改可省略）",
              "gutterTransition": "DEFAULT|COMPACT|BREATHING_WHITE|SILENT_PAUSE_WHITE|FADE_TO_DARK|DARK_SOLID|FADE_FROM_DARK|SOFT_MIST_FLASHBACK（可选，不改可省略）",
              "rationale": "简明说明本次改写如何提升画面与台词表现力并与前后镜衔接"
            }
        """.trimIndent()

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .callTimeout(210, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun buildRewritePrompt(
            context: ShotRewriteContext,
            preset: ShotRewritePreset,
            customInstruction: String = "",
            targetModelName: String = "",
            cloudSafetyTier: WebtoonCloudSafetyTier? = null
        ): String {
            val trimmedCustom = customInstruction.trim()
            val effectiveDirective = buildString {
                append("改写方向：${preset.label}\n")
                append("核心指导：${preset.instruction}")
                if (trimmedCustom.isNotEmpty()) {
                    append("\n补充自定义要求：$trimmedCustom")
                } else if (preset == ShotRewritePreset.CUSTOM) {
                    append("\n补充自定义要求：全面优化本镜的构图、画面表现力与台词节奏。")
                }
            }

            val prevBlock = context.previousShot?.let { shot ->
                formatShotBlock("上一镜（承接前情）", shot)
            } ?: "上一镜：无（当前为本章开场首格，需快速抓人入戏）"

            val currentBlock = formatShotBlock("当前待改写分镜", context.currentShot)

            val nextBlock = context.nextShot?.let { shot ->
                formatShotBlock("下一镜（衔接去向）", shot)
            } ?: "下一镜：无（当前为本章收尾末格，需注意情绪落点或悬念留白）"

            val relationshipSection = context.relationshipContext.trim().takeIf { it.isNotEmpty() }?.let {
                "\n$it"
            }.orEmpty()
            val voiceSection = context.characterVoiceContext.trim().takeIf { it.isNotEmpty() }?.let {
                "\n$it"
            }.orEmpty()
            val sceneAnchorSection = context.sceneAnchorHint.trim().takeIf { it.isNotEmpty() }?.let {
                "\n$it"
            }.orEmpty()
            val characterSection = context.characterNotes.trim().takeIf { it.isNotEmpty() }?.let {
                "\n角色设定与一致性备注：\n$it"
            }.orEmpty() + relationshipSection + voiceSection + sceneAnchorSection
            val directorLocks = buildList {
                if (context.actionBeat != WebtoonActionBeat.NONE) {
                    add("- 动作节拍：${context.actionBeat.label}（${context.actionBeat.promptDirective}）")
                }
                if (context.eyeLine != WebtoonEyeLine.NONE) {
                    add("- 视线引导：${context.eyeLine.label}（${context.eyeLine.promptDirective}）")
                }
                if (context.poseTemplateTag.isNotBlank()) {
                    add("- 姿势构图锚点：${context.poseTemplateTag.trim()}（改写时须保留对应姿态张力，勿改为站桩对话）")
                }
                if (context.compositeLayout != WebtoonCompositeLayout.NONE) {
                    add("- 复合分格排版：${context.compositeLayout.label}（${context.compositeLayout.promptDirective}）")
                }
                if (context.gutterTransition != WebtoonGutterTransition.DEFAULT) {
                    add("- 格间转场：${context.gutterTransition.label}（留白倍率 ${context.gutterTransition.heightMultiplier}x）")
                }
                if (context.microExpression != WebtoonMicroExpression.NONE) {
                    add("- 微表情梯度：${context.microExpression.label}（${context.microExpression.promptDirective}）")
                }
                if (context.detailInsertFocus != DetailInsertFocus.NONE) {
                    add("- 无脸局部特写：${context.detailInsertFocus.label}（${context.detailInsertFocus.promptDirective}）")
                }
                if (context.spatialAnchor != TwoShotSpatialAnchor.AUTO) {
                    add("- 主客位槽位：${context.spatialAnchor.label}（主导：${context.spatialAnchor.dominantSlotDirective}；承接：${context.spatialAnchor.receptiveSlotDirective}）")
                }
                if (context.heightContrast != TwoShotHeightContrast.AUTO) {
                    add("- 体型身高差：${context.heightContrast.label}（${context.heightContrast.promptDirective}）")
                }
                if (context.wardrobeState != WardrobeDishevelment.NEAT) {
                    add("- 衣着状态锁：${context.wardrobeState.name}（${context.wardrobeState.label}：${context.wardrobeState.promptDirective}；严禁回退至 NEAT）")
                }
                if (context.povMode != ShotPovMode.NONE) {
                    add("- 叙事视角：${context.povMode.label}（${context.povMode.promptDirective}）")
                }
                if (context.cameraAngle != ShotCameraAngle.EYE_LEVEL) {
                    add("- 机位角度：${context.cameraAngle.label}（${context.cameraAngle.promptDirective}）")
                }
                if (context.lightingPreset != WebtoonLightingPreset.AUTO) {
                    add("- 光影预设：${context.lightingPreset.label}（${context.lightingPreset.positiveDirective}）")
                }
                val arcHint = context.tensionArcGuidance.trim()
                if (arcHint.isNotEmpty()) {
                    add("- 张力阶梯约束：$arcHint")
                }
                if (isAgnesImageModel(targetModelName, context.targetModelFamily)) {
                    add("- ${com.huangguo.drama.domain.model.ToptoonScriptRules.AGNES_25_FLASH_SHOT_REWRITE_RULE}")
                } else if (cloudSafetyTier != null && isNaturalLanguageCloudModel(targetModelName, context.targetModelFamily)) {
                    add("- 云端视觉安全档位（${targetModelName.trim()}）：${cloudSafetyTier.promptGuidance}")
                }
            }
            val directorSection = if (directorLocks.isNotEmpty()) {
                "\n\n【当前分镜 V2 导演锁定约束（改写不得冲掉以下构图与节奏）】\n${directorLocks.joinToString("\n")}"
            } else ""

            return """
                作品：《${context.projectTitle.ifBlank { "未命名项目" }}》
                章节：${context.episodeTitle.ifBlank { "当前章节" }}
                画幅：${ComicAspectRatio.fromRatio(context.aspectRatio).displayName}
                画风：${context.visualStyle.ifBlank { "沿用相邻分格的风格" }}$characterSection$directorSection

                【上下文连戏参考】
                $prevBlock

                $currentBlock

                $nextBlock

                【本次改写指令】
                $effectiveDirective

                请严格按 JSON 格式输出改写方案，包含 visualPrompt、dialogue、rationale 三个字段；可选 V2 导演字段若无需调整请省略以保留原镜设定。
            """.trimIndent()
        }

        fun parseRewriteResponse(
            rawContent: String,
            fallbackShot: StoryboardShot,
            fallbackContext: ShotRewriteContext? = null,
            targetModelName: String = "",
            cloudSafetyTier: WebtoonCloudSafetyTier? = null
        ): Result<ShotRewriteProposal> {
            val extracted = extractJsonObjectPayload(rawContent)
            if (extracted.isBlank()) {
                return Result.failure(IllegalArgumentException("AI 改写响应为空或未包含有效 JSON"))
            }

            val parsedElement = try {
                lenientJson.parseToJsonElement(extracted)
            } catch (err: Exception) {
                return Result.failure(
                    IllegalArgumentException("AI 改写响应 JSON 解析失败")
                )
            }

            val obj = parsedElement as? JsonObject
                ?: return Result.failure(IllegalArgumentException("AI 改写响应顶层必须是 JSON 对象"))

            val visualRaw = obj.firstString("visualPrompt", "visual_prompt")
            val dialogueRaw = obj.firstString("dialogue", "lines")
            val rationaleRaw = obj.firstString("rationale", "reason", "explanation")

            if (visualRaw.isNullOrBlank() && dialogueRaw == null) {
                return Result.failure(
                    IllegalArgumentException("AI 改写未提供有效画面描述或对白")
                )
            }

            val narrationRaw = obj.firstString("narration")
            val monologueRaw = obj.firstString("innerMonologue", "inner_monologue", "monologue")
            val sfxRaw = obj.firstString("sfxText", "sfx_text", "sfx")
            val extraBubbles = (obj["extraBubbles"] as? JsonArray).orEmpty()
                .filterIsInstance<JsonObject>()
                .mapNotNull { item ->
                    val text = item.firstString("text")?.trim().orEmpty()
                    if (text.isEmpty()) return@mapNotNull null
                    val speaker = item.firstString("speaker")?.trim().orEmpty()
                    val styleName = item.firstString("style")?.trim()?.uppercase().orEmpty()
                    val style = runCatching { WebtoonBubbleStyle.valueOf(styleName) }
                        .getOrDefault(WebtoonBubbleStyle.STANDARD)
                    WebtoonExtraBubble(speaker = speaker, text = text, style = style)
                }

            val rawVisual = visualRaw?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackShot.visualPrompt
            val sanitizedVisual = sanitizeRewrittenVisualPrompt(rawVisual, targetModelName, cloudSafetyTier, fallbackContext?.targetModelFamily ?: ImageModelFamily.AUTO)
            val proposal = ShotRewriteProposal(
                visualPrompt = sanitizedVisual,
                dialogue = if (dialogueRaw != null) dialogueRaw.trim() else fallbackShot.dialogue,
                rationale = rationaleRaw?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_RATIONALE,
                narration = narrationRaw?.trim() ?: fallbackShot.narration,
                innerMonologue = monologueRaw?.trim().orEmpty(),
                sfxText = sfxRaw?.trim().orEmpty(),
                extraBubbles = extraBubbles,
                microExpression = obj.firstEnumOrDefault(
                    fallbackContext?.microExpression ?: WebtoonMicroExpression.NONE,
                    WebtoonMicroExpression.entries,
                    "microExpression",
                    "micro_expression"
                ),
                detailInsertFocus = obj.firstEnumOrDefault(
                    fallbackContext?.detailInsertFocus ?: DetailInsertFocus.NONE,
                    DetailInsertFocus.entries,
                    "detailInsertFocus",
                    "detail_insert_focus"
                ),
                spatialAnchor = obj.firstEnumOrDefault(
                    fallbackContext?.spatialAnchor ?: TwoShotSpatialAnchor.AUTO,
                    TwoShotSpatialAnchor.entries,
                    "spatialAnchor",
                    "spatial_anchor"
                ),
                heightContrast = obj.firstEnumOrDefault(
                    fallbackContext?.heightContrast ?: TwoShotHeightContrast.AUTO,
                    TwoShotHeightContrast.entries,
                    "heightContrast",
                    "height_contrast"
                ),
                wardrobeState = obj.firstEnumOrDefault(
                    fallbackContext?.wardrobeState ?: WardrobeDishevelment.NEAT,
                    WardrobeDishevelment.entries,
                    "wardrobeState",
                    "wardrobe_state"
                ),
                povMode = obj.firstEnumOrDefault(
                    fallbackContext?.povMode ?: ShotPovMode.NONE,
                    ShotPovMode.entries,
                    "povMode",
                    "pov_mode"
                ),
                actionBeat = obj.firstEnumOrDefault(
                    fallbackContext?.actionBeat ?: WebtoonActionBeat.NONE,
                    WebtoonActionBeat.entries,
                    "actionBeat",
                    "action_beat"
                ),
                eyeLine = obj.firstEnumOrDefault(
                    fallbackContext?.eyeLine ?: WebtoonEyeLine.NONE,
                    WebtoonEyeLine.entries,
                    "eyeLine",
                    "eye_line"
                ),
                poseTemplateTag = if (obj.containsKey("poseTemplateTag") || obj.containsKey("pose_template_tag")) {
                    obj.firstString("poseTemplateTag", "pose_template_tag")?.trim().orEmpty()
                } else {
                    fallbackContext?.poseTemplateTag.orEmpty()
                },
                compositeLayout = obj.firstEnumOrDefault(
                    fallbackContext?.compositeLayout ?: WebtoonCompositeLayout.NONE,
                    WebtoonCompositeLayout.entries,
                    "compositeLayout",
                    "composite_layout"
                ),
                gutterTransition = obj.firstEnumOrDefault(
                    fallbackContext?.gutterTransition ?: WebtoonGutterTransition.DEFAULT,
                    WebtoonGutterTransition.entries,
                    "gutterTransition",
                    "gutter_transition"
                ),
                cameraAngle = obj.firstEnumOrDefault(
                    fallbackContext?.cameraAngle ?: ShotCameraAngle.EYE_LEVEL,
                    ShotCameraAngle.entries,
                    "cameraAngle",
                    "camera_angle"
                ),
                lightingPreset = obj.firstEnumOrDefault(
                    fallbackContext?.lightingPreset ?: WebtoonLightingPreset.AUTO,
                    WebtoonLightingPreset.entries,
                    "lightingPreset",
                    "lighting_preset"
                )
            )
            return Result.success(proposal)
        }

        private fun formatShotBlock(header: String, shot: StoryboardShot): String {
            val narrationPart = shot.narration.trim().takeIf { it.isNotEmpty() }?.let {
                "\n- 旁白：$it"
            }.orEmpty()
            return """
                $header（第 ${shot.shotIndex} 格 | 景别：${shot.scale.name}(${shot.scale.label}) | 情绪：${shot.emotionMood}）
                - 画面描述：${shot.visualPrompt}
                - 台词：${shot.dialogue.ifBlank { "（无台词）" }}$narrationPart
            """.trimIndent()
        }

        private val SLOW_MOTION_SYSTEM_PROMPT = """
            你是一位精通韩国顶通（Toptoon）成人情感条漫分镜节奏的导演编剧。
            任务：将用户选中的 1 个关键高张力/亲密拍子，拆解扩写为指定数量（3～5 格）的慢动作微镜头组镜。
            节奏原则：
            - 第 1 格：眼神定格或贴近起势（CU / 俯仰角或主观凝视）
            - 第 2 格：局部感官特写（ECU / DETAIL_INSERT：手指紧攥、衣领滑落、喉结滚动、耳尖泛红）
            - 第 3 格：呼吸停顿与微表情反应（CU / LONG_EMOTION，可配气音低语或内心独白 innerMonologue）
            - 第 4～5 格：双人空间张力定格与情绪余韵（MS/CU / FULL_BLEED_HERO 或 LONG_EMOTION）
            - 衣着连续性：若原镜已处于褪卸或微乱状态，严禁回退至 NEAT，须维持或单调递进 wardrobeState。
            请严格只返回纯 JSON 对象：
            {
              "rationale": "简述组镜慢放节奏设计",
              "beats": [
                {
                  "scale": "CU",
                  "visualPrompt": "具体画面描述",
                  "dialogue": "短促台词或留空",
                  "narration": "客观旁白或留空",
                  "innerMonologue": "角色内心独白或留空",
                  "emotionMood": "情绪标签",
                  "cameraAngle": "EYE_LEVEL|LOW_ANGLE|HIGH_ANGLE|POV|DETAIL_INSERT",
                  "panelRhythm": "COMPACT_BEAT|STANDARD|LONG_EMOTION|FULL_BLEED_HERO",
                  "twoShotStaging": "NONE|OVER_DOMINANT|WALL_PIN|BACK_HUG|FACE_TO_FACE_CLOSE",
                  "wardrobeState": "NEAT|SLIGHTLY_LOOSE|DISHEVELED_FLUSHED|HEAVY_TENSION|OUTERWEAR_REMOVED|INNERWEAR_HALF_OFF|FULLY_UNDRESSED_DRAPED|FULLY_UNDRESSED",
                  "bubbleStyle": "STANDARD|WHISPER_FLOATING|MONOLOGUE_GRADIENT|TREMBLING_EMOTION",
                  "sfxText": "感官拟声词（按画面变化区分，如 咚… / 沙沙… / 屏息… / 扑通，避免每格重复同一拟声词）",
                  "povMode": "NONE|FIRST_PERSON_SUBJECTIVE|OVER_SHOULDER_INTIMATE|THIRD_PERSON_OBSERVER",
                  "microExpression": "NONE|RESTRAINED_BLUSH|WATERY_UNFOCUSED|BITING_LIP_TENSE|SWEAT_FLUSHED_BREATH|AFTERGLOW_SOFT",
                  "detailInsertFocus": "NONE|HANDS_WRIST_GRIP|NECK_COLLARBONE|WAIST_FABRIC_DRAPE|SHOES_FLOOR_PROPS",
                  "spatialAnchor": "AUTO|DOMINANT_TOP_RECEPTIVE_BOTTOM|DOMINANT_LEFT_RECEPTIVE_RIGHT|DOMINANT_RIGHT_RECEPTIVE_LEFT|DOMINANT_BACK_RECEPTIVE_FRONT",
                  "heightContrast": "AUTO|TALL_DOMINANT_PETITE_RECEPTIVE|MODERATE_CONTRAST|EQUAL_EYE_LEVEL",
                  "actionBeat": "NONE|ANTICIPATION|CONTACT|PEAK|AFTERGLOW",
                  "eyeLine": "NONE|LOOKING_LEFT|LOOKING_RIGHT|LOOKING_UP|LOOKING_DOWN|EYE_CONTACT_LOCKED|AVERTED_SHY",
                  "poseTemplateTag": "姿势构图锚点标签（可选，不改可省略）",
                  "compositeLayout": "NONE|INSET_BOTTOM_RIGHT|INSET_BOTTOM_LEFT|SPLIT_VERTICAL_LR|DIAGONAL_SPLIT_LR",
                  "gutterTransition": "DEFAULT|COMPACT|BREATHING_WHITE|SILENT_PAUSE_WHITE|FADE_TO_DARK|DARK_SOLID|FADE_FROM_DARK|SOFT_MIST_FLASHBACK"
                }
              ]
            }
        """.trimIndent()

        fun buildSlowMotionExpandPrompt(
            context: ShotRewriteContext,
            beatCount: Int,
            customInstruction: String = "",
            targetModelName: String = "",
            cloudSafetyTier: WebtoonCloudSafetyTier? = null
        ): String {
            val safeCount = beatCount.coerceIn(3, 5)
            val prevBlock = context.previousShot?.let { formatShotBlock("上一镜（承接前情）", it) } ?: "上一镜：无"
            val currentBlock = formatShotBlock("待扩写的原关键拍子", context.currentShot)
            val nextBlock = context.nextShot?.let { formatShotBlock("下一镜（衔接去向）", it) } ?: "下一镜：无"
            val directorNote = buildList {
                if (context.actionBeat != WebtoonActionBeat.NONE) add("动作节拍=${context.actionBeat.label}")
                if (context.eyeLine != WebtoonEyeLine.NONE) add("视线=${context.eyeLine.label}")
                if (context.poseTemplateTag.isNotBlank()) add("姿势锚点=${context.poseTemplateTag.trim()}")
                if (context.compositeLayout != WebtoonCompositeLayout.NONE) add("复合排版=${context.compositeLayout.label}")
                if (context.gutterTransition != WebtoonGutterTransition.DEFAULT) add("转场=${context.gutterTransition.label}")
                if (context.microExpression != WebtoonMicroExpression.NONE) add("微表情=${context.microExpression.label}")
                if (context.detailInsertFocus != DetailInsertFocus.NONE) add("无脸局部=${context.detailInsertFocus.label}")
                if (context.spatialAnchor != TwoShotSpatialAnchor.AUTO) add("主客槽位=${context.spatialAnchor.label}")
                if (context.heightContrast != TwoShotHeightContrast.AUTO) add("身高差=${context.heightContrast.label}")
                if (context.wardrobeState != WardrobeDishevelment.NEAT) add("衣着状态锁=${context.wardrobeState.name}(${context.wardrobeState.label}，严禁回退 NEAT)")
                if (context.povMode != ShotPovMode.NONE) add("视角=${context.povMode.label}")
                if (context.tensionArcGuidance.isNotBlank()) add("张力约束=${context.tensionArcGuidance.trim()}")
                if (isAgnesImageModel(targetModelName, context.targetModelFamily)) {
                    add(com.huangguo.drama.domain.model.ToptoonScriptRules.AGNES_25_FLASH_SHOT_REWRITE_RULE)
                } else if (cloudSafetyTier != null && isNaturalLanguageCloudModel(targetModelName, context.targetModelFamily)) {
                    add("云端视觉安全档位(${targetModelName.trim()})=${cloudSafetyTier.promptGuidance}")
                }
            }.takeIf { it.isNotEmpty() }?.let { "\n导演 V2 锁定上下文：${it.joinToString("；")}" }.orEmpty()
            val customNote = customInstruction.trim().takeIf { it.isNotEmpty() }?.let { "\n补充要求：$it" }.orEmpty()
            return """
                作品：《${context.projectTitle.ifBlank { "未命名项目" }}》 | 章节：${context.episodeTitle.ifBlank { "当前章节" }}
                画幅：${ComicAspectRatio.fromRatio(context.aspectRatio).displayName} | 画风：${context.visualStyle.ifBlank { "韩漫顶通厚涂" }}
                ${context.characterNotes.trim().takeIf { it.isNotEmpty() }?.let { "出场角色：$it" }.orEmpty()}$directorNote

                $prevBlock

                $currentBlock

                $nextBlock

                请将上述原分镜扩写为恰好 $safeCount 格连续慢动作微镜头组镜，严格保持人物、服化道与视线连戏。$customNote
            """.trimIndent()
        }

        fun parseSlowMotionExpansionResponse(
            rawContent: String,
            fallbackShot: StoryboardShot,
            targetBeatCount: Int,
            fallbackContext: ShotRewriteContext? = null,
            targetModelName: String = "",
            cloudSafetyTier: WebtoonCloudSafetyTier? = null
        ): Result<SlowMotionExpansionProposal> {
            val extracted = extractJsonObjectPayload(rawContent)
            if (extracted.isBlank()) {
                return Result.failure(IllegalArgumentException("慢动作扩镜响应为空或未包含有效 JSON"))
            }
            val obj = runCatching { lenientJson.parseToJsonElement(extracted) as? JsonObject }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("慢动作扩镜响应 JSON 解析失败"))
            val beatsArray = (obj["beats"] as? JsonArray) ?: (obj["shots"] as? JsonArray)
                ?: return Result.failure(IllegalArgumentException("慢动作扩镜响应缺少 beats 数组"))
            val parsed = beatsArray.filterIsInstance<JsonObject>().mapNotNull { item ->
                val visual = item.firstString("visualPrompt", "visual_prompt")?.trim().orEmpty()
                if (visual.isEmpty()) return@mapNotNull null
                val sanitizedVisual = sanitizeRewrittenVisualPrompt(visual, targetModelName, cloudSafetyTier, fallbackContext?.targetModelFamily ?: ImageModelFamily.AUTO)
                SlowMotionBeatItem(
                    scale = item.firstEnumOrDefault(fallbackShot.scale, ShotScale.entries, "scale"),
                    visualPrompt = sanitizedVisual,
                    dialogue = item.firstString("dialogue")?.trim().orEmpty(),
                    narration = item.firstString("narration")?.trim().orEmpty(),
                    innerMonologue = item.firstString("innerMonologue", "inner_monologue")?.trim().orEmpty(),
                    emotionMood = item.firstString("emotionMood", "emotion_mood")?.trim().orEmpty()
                        .ifBlank { fallbackShot.emotionMood },
                    cameraAngle = item.firstEnumOrDefault(ShotCameraAngle.EYE_LEVEL, ShotCameraAngle.entries, "cameraAngle", "camera_angle"),
                    panelRhythm = item.firstEnumOrDefault(WebtoonPanelRhythm.STANDARD, WebtoonPanelRhythm.entries, "panelRhythm", "panel_rhythm"),
                    twoShotStaging = item.firstEnumOrDefault(TwoShotStaging.NONE, TwoShotStaging.entries, "twoShotStaging", "two_shot_staging"),
                    wardrobeState = item.firstEnumOrDefault(
                        fallbackContext?.wardrobeState ?: WardrobeDishevelment.NEAT,
                        WardrobeDishevelment.entries,
                        "wardrobeState",
                        "wardrobe_state"
                    ),
                    bubbleStyle = item.firstEnumOrDefault(WebtoonBubbleStyle.STANDARD, WebtoonBubbleStyle.entries, "bubbleStyle", "bubble_style"),
                    sfxText = item.firstString("sfxText", "sfx_text", "sfx")?.trim().orEmpty(),
                    povMode = item.firstEnumOrDefault(
                        fallbackContext?.povMode ?: ShotPovMode.NONE,
                        ShotPovMode.entries,
                        "povMode",
                        "pov_mode"
                    ),
                    microExpression = item.firstEnumOrDefault(
                        fallbackContext?.microExpression ?: WebtoonMicroExpression.NONE,
                        WebtoonMicroExpression.entries,
                        "microExpression",
                        "micro_expression"
                    ),
                    detailInsertFocus = item.firstEnumOrDefault(
                        fallbackContext?.detailInsertFocus ?: DetailInsertFocus.NONE,
                        DetailInsertFocus.entries,
                        "detailInsertFocus",
                        "detail_insert_focus"
                    ),
                    spatialAnchor = item.firstEnumOrDefault(
                        fallbackContext?.spatialAnchor ?: TwoShotSpatialAnchor.AUTO,
                        TwoShotSpatialAnchor.entries,
                        "spatialAnchor",
                        "spatial_anchor"
                    ),
                    heightContrast = item.firstEnumOrDefault(
                        fallbackContext?.heightContrast ?: TwoShotHeightContrast.AUTO,
                        TwoShotHeightContrast.entries,
                        "heightContrast",
                        "height_contrast"
                    ),
                    actionBeat = item.firstEnumOrDefault(
                        fallbackContext?.actionBeat ?: WebtoonActionBeat.NONE,
                        WebtoonActionBeat.entries,
                        "actionBeat",
                        "action_beat"
                    ),
                    eyeLine = item.firstEnumOrDefault(
                        fallbackContext?.eyeLine ?: WebtoonEyeLine.NONE,
                        WebtoonEyeLine.entries,
                        "eyeLine",
                        "eye_line"
                    ),
                    poseTemplateTag = item.firstString("poseTemplateTag", "pose_template_tag")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: fallbackContext?.poseTemplateTag.orEmpty(),
                    compositeLayout = item.firstEnumOrDefault(
                        fallbackContext?.compositeLayout ?: WebtoonCompositeLayout.NONE,
                        WebtoonCompositeLayout.entries,
                        "compositeLayout",
                        "composite_layout"
                    ),
                    gutterTransition = item.firstEnumOrDefault(
                        fallbackContext?.gutterTransition ?: WebtoonGutterTransition.DEFAULT,
                        WebtoonGutterTransition.entries,
                        "gutterTransition",
                        "gutter_transition"
                    ),
                    extraBubbles = parseExtraBubbles(item["extraBubbles"] ?: item["extra_bubbles"]),
                    lightingPreset = item.firstEnumOrDefault(
                        fallbackContext?.lightingPreset ?: WebtoonLightingPreset.AUTO,
                        WebtoonLightingPreset.entries,
                        "lightingPreset",
                        "lighting_preset"
                    ),
                    dominantCharacterId = item.firstString("dominantCharacterId", "dominant_character_id", "dominantCharacter")
                        ?.trim().orEmpty()
                )
            }.take(5)
            if (parsed.size < 2) {
                return Result.failure(IllegalArgumentException("慢动作扩镜返回的有效镜头数不足（需至少 2 格）"))
            }
            val rationale = obj.firstString("rationale", "reason")?.trim().orEmpty()
                .ifBlank { "已将原镜拆解为 ${parsed.size} 格慢动作微镜头组镜。" }
            return Result.success(SlowMotionExpansionProposal(beats = parsed, rationale = rationale))
        }

        private fun slowMotionBeatPrompts(baseVisual: String, variant: Int): Triple<String, String, String> {
            val beat1 = when (variant) {
                0 -> "$baseVisual；第一拍定格双方贴近时的眼神交锋，睫毛轻颤，柔光勾勒眼底水光"
                1 -> "$baseVisual；斜侧浅景深定格逼近瞬间，呼吸距离缩至毫厘，目光压迫感拉满"
                else -> "$baseVisual；低光轮廓勾勒侧颜与颈侧线条，空气凝固，眼神短暂回避后再度相撞"
            }
            val beat2 = when (variant) {
                0 -> "$baseVisual；局部微距特写：修长手指缓缓收紧衣领与手腕，指节泛白，衣料轻褶摩擦"
                1 -> "$baseVisual；无脸局部特写：指腹掠过微散领口与肩线，布料褶皱被拉出细密张力"
                else -> "$baseVisual；近距微距特写：掌心稳稳扣住腰侧与袖口边缘，细微颤动与阴影层次清晰"
            }
            val beat3 = when (variant) {
                0 -> "$baseVisual；微表情慢放：呼吸停顿、双颊与耳尖染上自然红晕，唇瓣微启带气音张力"
                1 -> "$baseVisual；特写慢放：眉心微蹙又放松，眼尾泛红，气息起伏间话语半吞半吐"
                else -> "$baseVisual；近景微表情：喉结轻动、鼻尖与耳廓泛热，克制情绪在眼神里彻底松动"
            }
            return Triple(beat1, beat2, beat3)
        }

        private fun buildSlowMotionClimaxAndAfterglowBeats(
            shot: StoryboardShot,
            baseVisual: String,
            wardrobeForBeat: (Int) -> WardrobeDishevelment,
            sanitize: (String) -> String
        ): List<SlowMotionBeatItem> = listOf(
            SlowMotionBeatItem(
                scale = ShotScale.MS,
                visualPrompt = sanitize("$baseVisual；双人空间张力高潮定格，光影明暗对比拉满，情绪与肢体层次清晰"),
                dialogue = "",
                emotionMood = "高潮张力",
                cameraAngle = ShotCameraAngle.LOW_ANGLE,
                panelRhythm = WebtoonPanelRhythm.FULL_BLEED_HERO,
                twoShotStaging = if (shot.characterIds.size >= 2) TwoShotStaging.OVER_DOMINANT else TwoShotStaging.NONE,
                wardrobeState = wardrobeForBeat(3),
                sfxText = "扑通|咚—",
                microExpression = WebtoonMicroExpression.SWEAT_FLUSHED_BREATH
            ),
            SlowMotionBeatItem(
                scale = ShotScale.CU,
                visualPrompt = sanitize("$baseVisual；余韵缓释特写，散落碎发与微湿锁骨在逆光中留白，视线久久未移开"),
                dialogue = "",
                emotionMood = "余韵留白",
                cameraAngle = ShotCameraAngle.EYE_LEVEL,
                panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
                wardrobeState = wardrobeForBeat(4),
                bubbleStyle = WebtoonBubbleStyle.MONOLOGUE_GRADIENT,
                sfxText = "呼…",
                microExpression = WebtoonMicroExpression.AFTERGLOW_SOFT
            )
        )

        fun buildLocalSlowMotionFallback(
            shot: StoryboardShot,
            beatCount: Int = 4,
            initialWardrobeState: WardrobeDishevelment = WardrobeDishevelment.NEAT,
            targetModelName: String = "",
            cloudSafetyTier: WebtoonCloudSafetyTier? = null,
            targetModelFamily: ImageModelFamily = ImageModelFamily.AUTO
        ): SlowMotionExpansionProposal {
            val safeCount = beatCount.coerceIn(3, 5)
            val baseVisual = shot.visualPrompt.trim().ifBlank { "两人近距离对峙的暧昧瞬间" }
            val stages = WardrobeDishevelment.FULL_UNDRESS_PROGRESSION
            val startOrd = initialWardrobeState.ordinal
            val allowFullUndress = isAgnesImageModel(targetModelName, targetModelFamily) ||
                cloudSafetyTier == WebtoonCloudSafetyTier.RAW_UNCENSORED ||
                startOrd >= WardrobeDishevelment.HEAVY_TENSION.ordinal
            val maxOrd = if (allowFullUndress) stages.lastIndex else WardrobeDishevelment.OUTERWEAR_REMOVED.ordinal
            fun wardrobeForBeat(step: Int): WardrobeDishevelment =
                stages[(startOrd + step).coerceIn(startOrd.coerceAtMost(stages.lastIndex), maxOrd)]
            val variant = shot.shotIndex.coerceAtLeast(0) % 3
            val breathSfxPool = listOf("屏息…", "唔…", "轻喘…", "嘶…")
            val breathSfx = breathSfxPool[(shot.shotIndex.coerceAtLeast(0) + startOrd) % breathSfxPool.size]
            val (beat1Prompt, beat2Prompt, beat3Prompt) = slowMotionBeatPrompts(baseVisual, variant)
            val template = listOf(
                SlowMotionBeatItem(
                    scale = ShotScale.CU,
                    visualPrompt = sanitizeRewrittenVisualPrompt(beat1Prompt, targetModelName, cloudSafetyTier, targetModelFamily),
                    dialogue = "",
                    emotionMood = shot.emotionMood.ifBlank { "暧昧凝视" },
                    cameraAngle = ShotCameraAngle.POV,
                    panelRhythm = WebtoonPanelRhythm.COMPACT_BEAT,
                    wardrobeState = wardrobeForBeat(0),
                    sfxText = "咚…",
                    povMode = ShotPovMode.FIRST_PERSON_SUBJECTIVE,
                    microExpression = WebtoonMicroExpression.RESTRAINED_BLUSH
                ),
                SlowMotionBeatItem(
                    scale = ShotScale.ECU,
                    visualPrompt = sanitizeRewrittenVisualPrompt(beat2Prompt, targetModelName, cloudSafetyTier, targetModelFamily),
                    dialogue = "",
                    emotionMood = "感官特写",
                    cameraAngle = ShotCameraAngle.DETAIL_INSERT,
                    panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
                    wardrobeState = wardrobeForBeat(1),
                    sfxText = "沙沙…|轻蹭",
                    detailInsertFocus = DetailInsertFocus.HANDS_WRIST_GRIP
                ),
                SlowMotionBeatItem(
                    scale = ShotScale.CU,
                    visualPrompt = sanitizeRewrittenVisualPrompt(beat3Prompt, targetModelName, cloudSafetyTier, targetModelFamily),
                    dialogue = shot.dialogue,
                    narration = shot.narration.trim(),
                    innerMonologue = "",
                    emotionMood = "呼吸停顿",
                    cameraAngle = ShotCameraAngle.HIGH_ANGLE,
                    panelRhythm = WebtoonPanelRhythm.LONG_EMOTION,
                    wardrobeState = wardrobeForBeat(2),
                    bubbleStyle = WebtoonBubbleStyle.WHISPER_FLOATING,
                    sfxText = breathSfx,
                    microExpression = if (startOrd >= WardrobeDishevelment.HEAVY_TENSION.ordinal) {
                        WebtoonMicroExpression.SWEAT_FLUSHED_BREATH
                    } else {
                        WebtoonMicroExpression.BITING_LIP_TENSE
                    }
                ),
            ) + buildSlowMotionClimaxAndAfterglowBeats(
                shot = shot,
                baseVisual = baseVisual,
                wardrobeForBeat = ::wardrobeForBeat,
                sanitize = { sanitizeRewrittenVisualPrompt(it, targetModelName, cloudSafetyTier, targetModelFamily) }
            )
            return SlowMotionExpansionProposal(
                beats = template.take(safeCount),
                rationale = "已按顶通慢放节奏（眼神定格 → 局部细节 → 呼吸微表情 → 张力定格）拆解为 $safeCount 格微镜头。"
            )
        }

        private fun parseExtraBubbles(raw: kotlinx.serialization.json.JsonElement?): List<WebtoonExtraBubble> =
            (raw as? JsonArray).orEmpty()
                .filterIsInstance<JsonObject>()
                .mapNotNull { item ->
                    val text = item.firstString("text", "content", "line")?.trim().orEmpty()
                    if (text.isEmpty()) return@mapNotNull null
                    val speaker = item.firstString("speaker", "character_name", "name")?.trim().orEmpty()
                    val styleName = item.firstString("style", "bubble_style")?.trim()?.uppercase().orEmpty()
                    val style = runCatching { WebtoonBubbleStyle.valueOf(styleName) }
                        .getOrDefault(WebtoonBubbleStyle.STANDARD)
                    WebtoonExtraBubble(speaker = speaker, text = text, style = style)
                }

        private fun sanitizeRewrittenVisualPrompt(
            visualPrompt: String,
            targetModelName: String,
            cloudSafetyTier: WebtoonCloudSafetyTier?,
            targetModelFamily: ImageModelFamily = ImageModelFamily.AUTO
        ): String {
            if (cloudSafetyTier == null || visualPrompt.isBlank()) return visualPrompt
            if (!isNaturalLanguageCloudModel(targetModelName, targetModelFamily) || isAgnesImageModel(targetModelName, targetModelFamily)) return visualPrompt
            return cloudSafetyTier.sanitizeCloudVisualPrompt(visualPrompt)
        }

        private fun <T : Enum<T>> JsonObject.firstEnumOrDefault(
            fallback: T,
            entries: List<T>,
            vararg keys: String
        ): T {
            val raw = firstString(*keys)?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (raw.isEmpty()) return fallback
            return entries.firstOrNull { it.name == raw } ?: fallback
        }

        private fun extractJsonObjectPayload(raw: String): String = LlmJsonPayloads.extractJsonObjectPayload(raw)

        private fun JsonObject.firstString(vararg keys: String): String? {
            for (key in keys) {
                val element = this[key] ?: continue
                if (element is JsonPrimitive && element.isString) {
                    return element.contentOrNull
                }
            }
            return null
        }
    }
}
