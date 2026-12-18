package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.anthropicMessagesEndpoint
import com.huangguo.drama.agent.extractScriptResponseText
import com.huangguo.drama.agent.geminiGenerateContentEndpoint
import com.huangguo.drama.agent.inferLlmProviderKind
import com.huangguo.drama.agent.putOpenAiGenerationOptions
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.toScriptProtocolBody
import com.huangguo.drama.data.ScriptRequestBudget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

import com.huangguo.drama.domain.model.ComicAspectRatio
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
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
    val visualStyle: String = ""
)

/**
 * 单镜 AI 改写建议方案。
 */
data class ShotRewriteProposal(
    val visualPrompt: String,
    val dialogue: String,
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
        customInstruction: String = ""
    ): String = Companion.buildRewritePrompt(context, preset, customInstruction)

    fun parseRewriteResponse(
        rawContent: String,
        fallbackShot: StoryboardShot
    ): Result<ShotRewriteProposal> = Companion.parseRewriteResponse(rawContent, fallbackShot)

    suspend fun rewriteShot(
        config: LlmModelConfig,
        context: ShotRewriteContext,
        preset: ShotRewritePreset,
        customInstruction: String = "",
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
            val protocol = scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl))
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
                customInstruction = customInstruction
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
            val doPost: suspend () -> HttpCallResult = {
                circuitBreaker.withProviderRequest(config.providerLabel.ifBlank { model }, support) {
                if (protocol == ScriptChatProtocol.OPENAI || protocol == ScriptChatProtocol.ANTHROPIC) {
                    support.postJsonSseAssembled(endpoint, body, headers, protocol)
                } else {
                    support.postJson(endpoint, body, headers)
                }
                }
            }
            val send: suspend () -> HttpCallResult = {
                var resp = doPost()
                var attempt = 0
                while ((resp.code == 429 || resp.code == 503) && attempt < REWRITE_MAX_RETRIES) {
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
            val budget = currentCoroutineContext()[ScriptRequestBudget]
            val resp = if (budget == null) send() else budget.post(estimate, model, body, send)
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

            parseRewriteResponse(rawContent = content, fallbackShot = context.currentShot)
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

        private val THINK_BLOCK_REGEX = Regex(
            """<think\b[^>]*>[\s\S]*?</think>""",
            RegexOption.IGNORE_CASE
        )
        private val FENCE_REGEX = Regex("""```(?:[a-zA-Z0-9_-]+)?\s*([\s\S]*?)```""")
        private val UNCLOSED_FENCE_REGEX = Regex("""```(?:[a-zA-Z0-9_-]+)?\s*([\s\S]+)$""")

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
            customInstruction: String = ""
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

            val characterSection = context.characterNotes.trim().takeIf { it.isNotEmpty() }?.let {
                "\n角色设定与一致性备注：\n$it"
            }.orEmpty()

            return """
                作品：《${context.projectTitle.ifBlank { "未命名项目" }}》
                章节：${context.episodeTitle.ifBlank { "当前章节" }}
                画幅：${ComicAspectRatio.fromRatio(context.aspectRatio).displayName}
                画风：${context.visualStyle.ifBlank { "沿用相邻分格的风格" }}$characterSection

                【上下文连戏参考】
                $prevBlock

                $currentBlock

                $nextBlock

                【本次改写指令】
                $effectiveDirective

                请严格按 JSON 格式输出改写方案，包含 visualPrompt、dialogue、rationale 三个字段。
            """.trimIndent()
        }

        fun parseRewriteResponse(
            rawContent: String,
            fallbackShot: StoryboardShot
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

            val proposal = ShotRewriteProposal(
                visualPrompt = visualRaw?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackShot.visualPrompt,
                dialogue = if (dialogueRaw != null) dialogueRaw.trim() else fallbackShot.dialogue,
                rationale = rationaleRaw?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_RATIONALE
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

        private fun stripReasoningThinkBlocks(raw: String): String {
            if (raw.isEmpty()) return ""
            var cleaned = THINK_BLOCK_REGEX.replace(raw, "")
            val orphanThinkClose = cleaned.lastIndexOf("</think>", ignoreCase = true)
            if (orphanThinkClose >= 0) {
                cleaned = cleaned.substring(orphanThinkClose + "</think>".length)
            }
            return cleaned.trim()
        }

        private fun extractJsonObjectPayload(raw: String): String {
            val cleaned = stripReasoningThinkBlocks(raw)
            if (cleaned.isEmpty()) return ""

            val fencedBlocks = FENCE_REGEX.findAll(cleaned)
                .map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }
                .toList()
            val preferredFenced = fencedBlocks.firstOrNull { it.startsWith("{") }
            if (preferredFenced != null) {
                if (isValidJsonObject(preferredFenced)) return preferredFenced
                repairTruncatedJsonObject(preferredFenced)?.let { return it }
                return preferredFenced
            }
            if (fencedBlocks.isNotEmpty()) return fencedBlocks.first()

            val candidate = UNCLOSED_FENCE_REGEX.find(cleaned)
                ?.groupValues?.getOrNull(1)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: cleaned

            val firstBrace = candidate.indexOf('{')
            if (firstBrace < 0) return candidate

            extractBalancedJsonObjectFrom(candidate, firstBrace)
                ?.takeIf { isValidJsonObject(it) }
                ?.let { return it }

            repairTruncatedJsonObject(candidate.substring(firstBrace))
                ?.let { return it }

            val lastBrace = candidate.lastIndexOf('}')
            return if (lastBrace > firstBrace) {
                candidate.substring(firstBrace, lastBrace + 1)
            } else {
                candidate.substring(firstBrace)
            }
        }

        private fun extractBalancedJsonObjectFrom(source: String, startIdx: Int): String? {
            if (startIdx !in source.indices || source[startIdx] != '{') return null
            val stack = ArrayDeque<Char>()
            var inString = false
            var escaped = false
            for (i in startIdx until source.length) {
                val ch = source[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    '{', '[' -> stack.addLast(ch)
                    '}' -> {
                        if (stack.isEmpty() || stack.last() != '{') return null
                        stack.removeLast()
                        if (stack.isEmpty()) return source.substring(startIdx, i + 1)
                    }
                    ']' -> {
                        if (stack.isEmpty() || stack.last() != '[') return null
                        stack.removeLast()
                    }
                }
            }
            return null
        }

        private fun isValidJsonObject(candidate: String): Boolean {
            if (candidate.isBlank()) return false
            return runCatching { lenientJson.parseToJsonElement(candidate) is JsonObject }
                .getOrDefault(false)
        }

        private fun repairTruncatedJsonObject(truncated: String): String? {
            val clean = truncated.trim()
            if (!clean.startsWith("{")) return null

            var inString = false
            var escaped = false
            var lastCommaOutsideString = -1
            val stack = ArrayDeque<Char>()

            for (i in clean.indices) {
                val ch = clean[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (ch == '\\') {
                        escaped = true
                    } else if (ch == '"') {
                        inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    '{', '[' -> stack.addLast(ch)
                    '}' -> if (stack.isNotEmpty() && stack.last() == '{') stack.removeLast()
                    ']' -> if (stack.isNotEmpty() && stack.last() == '[') stack.removeLast()
                    ',' -> if (stack.size == 1) lastCommaOutsideString = i
                }
            }

            if (!inString && stack.size == 1 && stack.last() == '{' && !clean.endsWith(':')) {
                val closed = clean.removeSuffix(",") + "}"
                if (isValidJsonObject(closed)) return closed
            }
            if (lastCommaOutsideString <= 0) return null
            val completeFields = clean.substring(0, lastCommaOutsideString) + "}"
            return completeFields.takeIf { isValidJsonObject(it) }
        }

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
