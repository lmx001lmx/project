package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.domain.DialogueCheck
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelCharacterNameExtractor

import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.WebtoonBubbleStyle
import com.huangguo.drama.data.WebtoonExtraBubble
import com.huangguo.drama.data.ShotCameraAngle
import com.huangguo.drama.data.ShotDirectionAutoTagger
import com.huangguo.drama.data.ShotImageSettings
import com.huangguo.drama.data.TwoShotHeightContrast
import com.huangguo.drama.data.TwoShotSpatialAnchor
import com.huangguo.drama.data.TwoShotStaging
import com.huangguo.drama.data.DetailInsertFocus
import com.huangguo.drama.data.ShotPovMode
import com.huangguo.drama.data.TriadSceneLayering
import com.huangguo.drama.data.WebtoonLightingPreset
import com.huangguo.drama.data.WebtoonMicroExpression
import com.huangguo.drama.data.WebtoonTensionArcPreset
import com.huangguo.drama.data.WardrobeDishevelment
import com.huangguo.drama.data.WebtoonPanelRhythm
import com.huangguo.drama.data.estimateModelRequestCny
import com.huangguo.drama.domain.model.ScriptImageModelTarget
import com.huangguo.drama.domain.model.ToptoonScriptRules
import com.huangguo.drama.domain.model.WebtoonCloudSafetyTier
import com.huangguo.drama.domain.model.WebtoonActionBeat
import com.huangguo.drama.domain.model.WebtoonCompositeLayout
import com.huangguo.drama.domain.model.WebtoonEyeLine
import com.huangguo.drama.domain.model.WebtoonGutterTransition
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.CharacterNameMatcher
import com.huangguo.drama.domain.model.CharacterRoleTier
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.agent.AgentExecutionConfig
import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.anthropicMessagesEndpoint
import com.huangguo.drama.agent.extractScriptFinishReason
import com.huangguo.drama.agent.extractScriptResponseText
import com.huangguo.drama.agent.geminiGenerateContentEndpoint
import com.huangguo.drama.agent.geminiStreamGenerateContentEndpoint
import com.huangguo.drama.agent.inferLlmProviderKind
import com.huangguo.drama.agent.putOpenAiGenerationOptions
import com.huangguo.drama.agent.scriptChatProtocol
import com.huangguo.drama.agent.scriptProviderAuthHeaders
import com.huangguo.drama.agent.toScriptProtocolBody
import kotlinx.serialization.json.JsonObjectBuilder
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okio.ByteString.Companion.encodeUtf8
import java.util.UUID
import java.util.logging.Logger
import kotlin.math.round
import kotlin.random.Random

class LlmScriptGenerator(
    val support: HttpAdapterSupport,
    private val circuitBreaker: ProviderCircuitBreaker? = null
) {
    val checkpoints = ChapterCheckpoints()
    var defaultBudgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null

    suspend fun clearCheckpointsForProject(rootDir: java.io.File?, projectId: String) {
        checkpoints.clearProject(rootDir, projectId)
    }

    suspend fun scriptRequestBody(
        config: LlmModelConfig,
        temperature: Double = config.temperature.toDouble(),
        maxTokens: Int = DEFAULT_LLM_MAX_TOKENS,
        messages: JsonObjectBuilder.() -> Unit
    ): String {
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        val profile = execution?.scriptProfile
        if (execution != null) check(profile != null && execution.script == config) { "编剧连接已变化，请重新核对模型" }
        return buildJsonObject {
            put("model", config.modelName.ifBlank { "deepseek-chat" })
            if (profile == null) {
                put("temperature", temperature)
                put("max_tokens", maxTokens)
            } else {
                // Only scale the stock Gemini allowance. Zero and custom profile limits are intentional.
                val useShotBudget = profile.maxTokens == DEFAULT_LLM_MAX_TOKENS && maxTokens > profile.maxTokens &&
                    config.modelName.contains("gemini", ignoreCase = true)
                putOpenAiGenerationOptions(if (useShotBudget) profile.copy(maxTokens = maxTokens) else profile)
            }
            messages()
        }.toString()
    }

    /**
     * Wire protocol of a script request: the bound slot profile when the request runs inside the
     * agent execution context, otherwise what the configured base URL actually speaks.
     */
    internal suspend fun scriptProtocolFor(config: LlmModelConfig): ScriptChatProtocol {
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
        return scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
    }

    internal suspend fun scriptEndpoint(config: LlmModelConfig): String =
        when (scriptProtocolFor(config)) {
            ScriptChatProtocol.OPENAI -> {
                val base = support.normalizeBaseUrl(config.baseUrl)
                if (base.endsWith("/chat/completions", ignoreCase = true)) base else "$base/chat/completions"
            }
            ScriptChatProtocol.ANTHROPIC -> anthropicMessagesEndpoint(config.baseUrl)
            ScriptChatProtocol.GEMINI -> geminiGenerateContentEndpoint(
                config.baseUrl,
                config.modelName.ifBlank { "deepseek-chat" }
            )
        }

    private fun scriptBackoffDelayMs(attempt: Int, retryAfterMs: Long?): Long {
        val retryAfter = retryAfterMs?.takeIf { it > 0 }
        if (retryAfter != null) return retryAfter.coerceAtMost(SCRIPT_MAX_BACKOFF_MS)
        val exponential = SCRIPT_BASE_BACKOFF_MS * (1L shl attempt)
        return (exponential + Random.nextLong(100, 450)).coerceAtMost(SCRIPT_MAX_BACKOFF_MS)
    }

    /** 401 / 402 / 403 are configuration failures: falling back to an offline script would hide them. */
    internal fun Throwable.isFatalProviderAuthFailure(): Boolean =
        this is AdapterException && httpCode in FATAL_PROVIDER_AUTH_CODES

    internal suspend fun postScriptRequest(
        budgetGate: (suspend (Double, String) -> Unit)?,
        config: LlmModelConfig,
        endpoint: String,
        body: String,
        action: String
    ): HttpCallResult {
        val model = config.modelName.ifBlank { "deepseek-chat" }
        val label = "$action($model)"
        val estimate = estimateModelRequestCny(body.length)
        val providerId = config.providerLabel.trim().ifEmpty { model }
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
        val protocol = scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
        // The OpenAI-compatible body is posted byte-for-byte; only the native protocols are translated.
        val requestBody = if (protocol == ScriptChatProtocol.OPENAI) {
            body
        } else {
            val parsed = JsonPathExtractor.parseOrNull(body) as? JsonObject
                ?: throw AdapterException(0, "编剧请求体无法解析为 JSON 对象，已拒绝按错误协议发送")
            parsed.toScriptProtocolBody(protocol, profile).toString()
        }
        val headers = scriptProviderAuthHeaders(protocol, config.apiKey)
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
                val response = support.postJsonSseAssembled(targetEndpoint, requestBody, headers, protocol, timeoutSec)
                if (submission?.unresolved == true && response.code !in 200..299) {
                    checkScriptResponse(response, protocol)
                    throw BudgetExceededException("HTTP ${response.code}，编剧请求费用待核实，已停止自动重试")
                }
                response
            } catch (error: java.io.IOException) {
                if (error is java.net.ConnectException || error is java.net.UnknownHostException ||
                    error is java.net.NoRouteToHostException) {
                    submission?.connectionFailedBeforeSend()
                } else if (submission?.unresolved == true) {
                    throw BudgetExceededException("编剧请求中断，费用待核实，已停止自动重试：${error.message}")
                }
                throw error
            }
        }
        val send: suspend () -> HttpCallResult = {
            // One permit and one billing reservation cover every attempt of this request.
            circuitBreaker.withProviderRequest(providerId, support) {
                var resp = doPost()
                var attempt = 0
                while ((resp.code == 429 || resp.code == 503) && attempt < SCRIPT_MAX_RETRIES) {
                    checkScriptResponse(resp, protocol)
                    val submission = currentCoroutineContext()[ModelSubmission]
                    // An unresolved submission may already have been charged upstream; never replay it.
                    if (submission?.unresolved == true) break
                    val delayMs = scriptBackoffDelayMs(attempt, resp.retryAfterMs)
                    submission?.prepareRetry()
                    delay(delayMs)
                    attempt++
                    resp = doPost()
                }
                resp
            }
        }
        (budgetGate ?: defaultBudgetGate)?.invoke(estimate, label)
        val budget = currentCoroutineContext()[ScriptRequestBudget] ?: return send()
        return budget.post(estimate, model, body, send)
    }
    @OptIn(ExperimentalSerializationApi::class)
    val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        allowTrailingComma = true
        explicitNulls = false
    }

    internal fun panelFraming(aspect: ComicAspectRatio, visualStyle: String): String =
        "${aspect.displayName}，${visualStyle.trim().ifBlank { "漫画单格，构图清晰，造型统一" }}"

    suspend fun generateEpisodesAndShots(
        projectId: String,
        title: String,
        genre: DramaGenre,
        premise: String,
        characters: List<CharacterAsset>,
        episodeCount: Int,
        shotsPerEpisode: Int,
        defaultProviderId: String,
        llmConfig: LlmModelConfig,
        storyMemorySummary: String = "",
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
        visualStyle: String = "",
        tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null
    ): ScriptGenerationOutput {
        val aspect = ComicAspectRatio.fromRatio(aspectRatio)
        if (llmConfig.apiKey.isBlank() || llmConfig.baseUrl.isBlank()) {
            return buildStructuredOfflineScript(
                projectId = projectId,
                title = title,
                genre = genre,
                premise = premise,
                characters = characters,
                episodeCount = episodeCount,
                shotsPerEpisode = shotsPerEpisode,
                defaultProviderId = defaultProviderId,
                note = "未配置编剧大模型 Key，已使用原著忠实本地分镜引擎生成结构化分镜",
                aspectRatio = aspect.ratio,
                visualStyle = visualStyle
            )
        }

        val endpoint = scriptEndpoint(llmConfig)
        val charSummary = if (characters.isEmpty()) {
            "请严格从原文/梗概中提取真实出场人物，严禁杜撰不存在的角色"
        } else {
            characters.joinToString("；") { "${it.name}(${it.roleTag}): ${it.appearancePrompt}" }
        }

        val systemPrompt = """
            你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
            核心创作准则：
            1. 严格忠实原著文本、时代背景、人物关系与自然叙事节奏，严禁套用微短剧套路或杜撰夸张反转；
            2. 每个分镜清晰区分画面描述（visualPrompt）、原著旁白（narration）与原著人物对白（dialogue），无对白镜头留空 dialogue；
            3. hookEnding 写强悬念/越界临界点/被撞破瞬间等商业条漫付费卡点（无明显悬念则留空字符串 ""）。
            $PANEL_RULES
            ${ToptoonScriptRules.buildSharedWebtoonPromptBlock(
                enableToptoonRules = true,
                cloudSafetyTier = cloudSafetyTier,
                tensionArcGuidance = tensionArcPreset.promptGuidance,
                tensionArcLabel = tensionArcPreset.label,
                relationshipContext = relationshipContext,
                characterVoiceContext = characterVoiceContext,
                episodeNumber = 1,
                sparseJsonForLongChapter = shotsPerEpisode >= ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS,
                includeCliffhangerGuidance = true,
                forStoryboardDialogueSchema = true,
                targetAgnesImage = currentCoroutineContext()[ScriptImageModelTarget]?.targetAgnesImage == true
            )}
            【长篇漫画脚本扩写模式】依据梗概自然展开叙事，补全角色设定和场景环境。
            必须严格只返回纯 JSON，格式如下：
            {
              "characters": [
                {
                  "name": "角色名",
                  "roleTag": "主角|配角|关键人物",
                  "appearancePrompt": "角色外貌与年龄气质锚点描述",
                  "wardrobePrompt": "符合时代与原著描写的服装与配饰"
                }
              ],
              "scenes": [
                {
                  "name": "场景名",
                  "environmentPrompt": "空间环境与美术陈设细节",
                  "lightingStyle": "场景光影与氛围风格"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": 1,
                  "title": "第1章：...",
                  "synopsis": "本章客观剧情梗概",
                  "hookEnding": "章末付费卡点/强悬念或越界临界点（无则留空）",
                  "shots": [
                    {
                      "scale": "ECU|CU|MS|WS|OTS",
                      "characterName": "角色名",
                      "sceneName": "对应 scenes 中的场景名",
                      "visualPrompt": "${aspect.displayName}漫画单格纯画面描述（仅写主体、动作、手眼微细节、景别、光影与场景；严禁抽象情绪词、文学比喻、对话引文）",
                      "narration": "忠实原著的旁白（无则留空）",
                      "dialogue": "原著人物真实对白（无则留空）",
                      "extraBubbles": [{"speaker": "另一说话人（单人可省略）", "text": "打断/低语短句", "style": "WHISPER_FLOATING"}],
                      "emotionMood": "原著氛围情绪标签",
                      "shotAngle": "EYE_LEVEL|HIGH_ANGLE|LOW_ANGLE|POV|DETAIL_INSERT",
                      "panelRhythm": "COMPACT_BEAT|STANDARD|LONG_EMOTION|FULL_BLEED_HERO",
                      "lightingPreset": "AUTO|TOPTOON_SOFT_GLOW|DARK_ROOM_RIM|CURTAIN_BACKLIGHT|FLUSHED_CLOSEUP",
                      "twoShotStaging": "NONE|OVER_DOMINANT|WALL_PIN|BACK_HUG|FACE_TO_FACE_CLOSE",
                      "dominantCharacterId": "主导角色名（双人可选）",
                      "spatialAnchor": "AUTO|DOMINANT_TOP_RECEPTIVE_BOTTOM|DOMINANT_LEFT_RECEPTIVE_RIGHT|DOMINANT_RIGHT_RECEPTIVE_LEFT|DOMINANT_BACK_RECEPTIVE_FRONT",
                      "heightContrast": "AUTO|TALL_DOMINANT_PETITE_RECEPTIVE|MODERATE_CONTRAST|EQUAL_EYE_LEVEL",
                      "wardrobeState": "NEAT|SLIGHTLY_LOOSE|DISHEVELED_FLUSHED|HEAVY_TENSION|OUTERWEAR_REMOVED|INNERWEAR_HALF_OFF|FULLY_UNDRESSED_DRAPED|FULLY_UNDRESSED",
                      "characterWardrobeStates": {"角色名": "着装阶段枚举（不对称时可选）"},
                      "microExpression": "NONE|RESTRAINED_BLUSH|WATERY_UNFOCUSED|BITING_LIP_TENSE|SWEAT_FLUSHED_BREATH|AFTERGLOW_SOFT",
                      "detailInsertFocus": "NONE|HANDS_WRIST_GRIP|NECK_COLLARBONE|WAIST_FABRIC_DRAPE|SHOES_FLOOR_PROPS",
                      "triadLayering": "NONE|FOREGROUND_INTIMATE_BG_OBLIVIOUS|DOORWAY_EAVESDROP|UNDER_TABLE_COVERT",
                      "gutterTransition": "DEFAULT|COMPACT|BREATHING_WHITE|SILENT_PAUSE_WHITE|FADE_TO_DARK|DARK_SOLID|FADE_FROM_DARK|SOFT_MIST_FLASHBACK",
                      "gutterHeightMultiplier": 1.0,
                      "compositeLayout": "NONE|INSET_BOTTOM_RIGHT|INSET_BOTTOM_LEFT|SPLIT_VERTICAL_LR|DIAGONAL_SPLIT_LR",
                      "insetFocusPrompt": "画中画副格特写描述（可选）",
                      "actionBeat": "NONE|ANTICIPATION|CONTACT|PEAK|AFTERGLOW",
                      "eyeLine": "NONE|LOOKING_LEFT|LOOKING_RIGHT|LOOKING_UP|LOOKING_DOWN|EYE_CONTACT_LOCKED|AVERTED_SHY",
                      "poseTemplateTag": "姿势标签（如壁咚/背后环抱/俯身压制，可选）",
                      "bubbleStyle": "STANDARD|WHISPER_FLOATING|MONOLOGUE_GRADIENT|TREMBLING_EMOTION",
                      "povMode": "NONE|FIRST_PERSON_SUBJECTIVE|OVER_SHOULDER_INTIMATE|THIRD_PERSON_OBSERVER",
                      "sfxText": "扑通|哈啊…（可选）",
                      "innerMonologue": "角色心声独白（可选，勿混入 narration）"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val memoryBlock = if (storyMemorySummary.isNotBlank()) {
            "前情提要与伏笔记忆（请严格承接，不要吃书）：\n$storyMemorySummary\n"
        } else {
            ""
        }
        val safeEpisodeCount = episodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)
        val safeShotsPerEpisode = shotsPerEpisode.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
        val userPrompt = """
            作品名：《$title》
            题材：${genre.label}
            画幅：${aspect.displayName}
            视觉风格：${visualStyle.ifBlank { "沿用原著设定" }}
            核心故事梗概：$premise
            已有角色参考：$charSummary
            ${memoryBlock}请提取角色库与场景库，并生成 $safeEpisodeCount 章，每章约 $safeShotsPerEpisode 个连续漫画分镜（每个镜头务必填写 sceneName、characterName、narration 与 dialogue）。
        """.trimIndent()

        val body = scriptRequestBody(llmConfig, maxTokens = scriptMaxTokensForTarget(safeEpisodeCount * safeShotsPerEpisode)) {
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            })
        }.toString()

        val (bundle) = storyboardResponse(projectId, budgetGate, llmConfig, endpoint, body, "编剧脚本生成",
            expectedEpisodes = safeEpisodeCount)
        return mapBundleToDomain(
            projectId = projectId,
            existingCharacters = characters,
            defaultProviderId = defaultProviderId,
            bundle = bundle,
            usedRemote = true,
            note = "已通过 ${llmConfig.modelName} 生成 ${bundle.episodes.size} 集 AI 分镜"
        )
    }

    /**
     * Phase 0 卷批统筹 LLM 规划：在批量拆镜前调用大模型生成格数预算与高潮/道具前瞻提示，
     * 未配置 Key、请求失败或 JSON 无效时自动无缝回退到离线确定性基线。
     */
    suspend fun planArcTreatment(
        config: LlmModelConfig,
        project: DramaProject,
        chapters: List<ArcChapterDigest>,
        defaultTargetShotCount: Int = 64,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): ArcTreatmentPlan {
        val fallback = ArcTreatmentPlanner.buildLocalBaselinePlan(
            projectId = project.id,
            chapters = chapters,
            defaultTargetShotCount = defaultTargetShotCount
        )
        if (chapters.isEmpty() || config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return fallback
        }
        return try {
            val endpoint = scriptEndpoint(config)
            val prompt = ArcTreatmentPlanner.buildPrompt(project, chapters, defaultTargetShotCount)
            val body = scriptRequestBody(config) {
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", "system")
                        put("content", "你是韩漫总编剧与制作统筹。请严格仅输出合法 JSON，不要附加任何解释或代码块围栏。")
                    })
                    add(buildJsonObject {
                        put("role", "user")
                        put("content", prompt)
                    })
                })
            }.toString()
            val response = postScriptRequest(budgetGate, config, endpoint, body, "ArcTreatment卷批统筹")
            val execution = currentCoroutineContext()[AgentExecutionConfig]
            val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
            val protocol = scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
            checkScriptResponse(response, protocol)
            if (response.code !in 200..299) return fallback
            val parsedRoot = JsonPathExtractor.parseOrNull(response.body) as? JsonObject ?: return fallback
            val rawText = extractScriptResponseText(parsedRoot, protocol).trim()
            val jsonSlice = LlmJsonPayloads.extractJsonObjectPayload(rawText)
            ArcTreatmentPlanner.parseOrFallback(jsonSlice, project.id, fallback)
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (ae: AdapterException) {
            if (ae.httpCode == 401 || ae.httpCode == 402 || ae.httpCode == 403) throw ae
            fallback
        } catch (_: Exception) {
            fallback
        }
    }

    suspend fun generateNextEpisodeContinuation(
        config: LlmModelConfig,
        project: DramaProject,
        previousEpisodes: List<Episode>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        previousLastShot: StoryboardShot? = null,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        sourceNovelText: String = "",
        targetShotCount: Int = 0,
        tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null
    ): GeneratedScriptResult {
        val nextEpisodeNumber = (previousEpisodes.maxOfOrNull { it.episodeNumber } ?: 0).coerceAtLeast(0) + 1
        val sortedPrev = previousEpisodes.sortedBy { it.episodeNumber }
        val latestEpisode = sortedPrev.lastOrNull()
        val latestMemorySummary = NovelHandoff.memory(*sortedPrev.map { it.storyMemorySummary }
            .filter(String::isNotBlank).takeLast(4).toTypedArray())
        val trimmedSourceNovel = sourceNovelText.trim()
        val resolvedShotCount = when {
            targetShotCount > 0 -> targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
            trimmedSourceNovel.isNotEmpty() -> computeDynamicShotCount(trimmedSourceNovel.length)
            else -> 4
        }

        if (trimmedSourceNovel.isNotEmpty()) {
            return adaptNovelChapterFaithfully(
                config = config,
                project = project,
                chapterNumber = nextEpisodeNumber,
                chapterTitle = "第${nextEpisodeNumber}章",
                chapterText = sourceNovelText,
                existingCharacters = characters,
                existingScenes = scenes,
                previousChapterSummary = latestMemorySummary,
                targetShotCount = resolvedShotCount,
                budgetGate = budgetGate,
                tensionArcPreset = tensionArcPreset,
                relationshipContext = relationshipContext,
                characterVoiceContext = characterVoiceContext,
                cloudSafetyTier = cloudSafetyTier
            )
        }

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildOfflineEpisodeContinuation(
                project = project,
                nextEpisodeNumber = nextEpisodeNumber,
                latestEpisode = latestEpisode,
                previousMemorySummary = latestMemorySummary,
                characters = characters,
                scenes = scenes,
                previousLastShot = previousLastShot,
                sourceNovelText = trimmedSourceNovel,
                targetShotCount = resolvedShotCount,
                note = "未配置编剧大模型 Key，已使用原著连载本地引擎生成第${nextEpisodeNumber}章"
            )
        }

        val endpoint = scriptEndpoint(config)
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)

        val characterContext = if (characters.isEmpty()) {
            "暂无预设角色，请依据作品与原文自然提取真实人物"
        } else {
            characters.joinToString("\n") { char ->
                val outfit = char.outfitState.trim().ifBlank { char.wardrobePrompt.trim() }
                "- ${char.name}（${char.roleTag}）：外貌=${char.appearancePrompt}；当前造型状态(outfitState)=${outfit}"
            }
        }

        val sceneContext = if (scenes.isEmpty()) {
            "暂无预设场景，请依据剧情延续复用或新建场景"
        } else {
            scenes.joinToString("\n") { scene ->
                "- ${scene.name}：${scene.environmentPrompt}（光影：${scene.lightingStyle}）"
            }
        }

        val prevHistoryBlock = if (sortedPrev.isEmpty()) {
            "当前为第1章开篇。"
        } else {
            sortedPrev.takeLast(3).joinToString("\n") { ep ->
                val tailInfo = ep.hookEnding.trim().takeIf { it.isNotEmpty() }?.let { "；章末余韵=$it" }.orEmpty()
                "第${ep.episodeNumber}章《${ep.title}》：梗概=${ep.synopsis}$tailInfo"
            }
        }

        val lastShotBlock = if (previousLastShot != null) {
            "上章末镜画面：${previousLastShot.visualPrompt}\n上章末镜旁白：${previousLastShot.narration}\n上章末镜对白：${previousLastShot.dialogue}"
        } else {
            "上章末镜：无具体分镜记录，请直接承接上章剧情脉络。"
        }

        val systemPrompt = """
            你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
            当前任务：在已有跨章上下文基础上，自然承接上一章的剧情进展、人物状态与末镜画面，创作第 $nextEpisodeNumber 章的漫画分镜脚本，并输出更新后的客观剧情记忆总结（storyMemorySummary）。
            核心要求：
            1. 严格保持前后章节的时空、人物外貌、当前 outfitState 造型与伏笔连续性，优先复用已有角色与场景名称；
            2. 若提供了本章原著小说正文，必须严格忠实原文逐段拆解，完整保留原著旁白（narration）与真实对白（dialogue），严禁加入微短剧套话或强行反转；
            3. hookEnding 写本章商业付费卡点（强悬念/越界临界点/撞破瞬间，忠实原著模式下无明显悬念则留空字符串 ""），storyMemorySummary 汇总截至第 $nextEpisodeNumber 章的最新剧情进展、人物状态变化与未解伏笔。
            $PANEL_RULES
            ${ToptoonScriptRules.buildSharedWebtoonPromptBlock(
                enableToptoonRules = true,
                cloudSafetyTier = cloudSafetyTier,
                tensionArcGuidance = tensionArcPreset.promptGuidance,
                tensionArcLabel = tensionArcPreset.label,
                relationshipContext = relationshipContext,
                characterVoiceContext = characterVoiceContext,
                episodeNumber = nextEpisodeNumber,
                sparseJsonForLongChapter = resolvedShotCount >= ToptoonScriptRules.COMMERCIAL_CHUNK_MAX_PANELS,
                includeCliffhangerGuidance = trimmedSourceNovel.isBlank(),
                forStoryboardDialogueSchema = true,
                targetAgnesImage = currentCoroutineContext()[ScriptImageModelTarget]?.targetAgnesImage == true
            )}
            必须严格只返回纯 JSON，格式如下：
            {
              "storyMemorySummary": "截至第${nextEpisodeNumber}章结束的最新客观剧情记忆与伏笔追踪总结",
              "characters": [
                {
                  "name": "角色名",
                  "roleTag": "主角|配角|关键人物",
                  "appearancePrompt": "角色外貌描述",
                  "wardrobePrompt": "服装描述"
                }
              ],
              "scenes": [
                {
                  "name": "场景名",
                  "environmentPrompt": "${aspect.ratio}空间环境细节",
                  "lightingStyle": "场景光影氛围"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": $nextEpisodeNumber,
                  "title": "第${nextEpisodeNumber}章：...",
                  "synopsis": "本章客观剧情梗概",
                  "hookEnding": "章末付费卡点/强悬念或越界临界点（无则留空）",
                  "storyMemorySummary": "本章更新后的客观剧情记忆总结",
                  "shots": [
                    {
                      "scale": "ECU|CU|MS|WS|OTS",
                      "characterName": "角色名",
                      "sceneName": "场景名",
                      "visualPrompt": "${aspect.displayName}漫画单格纯画面描述（仅写主体、动作、手眼微细节、景别、光影与场景；严禁抽象情绪词、文学比喻、对话引文）",
                      "narration": "忠实原著的旁白（无则留空）",
                      "dialogue": "原著人物真实对白（无则留空）",
                      "extraBubbles": [{"speaker": "另一说话人（单人可省略）", "text": "打断/低语短句", "style": "WHISPER_FLOATING"}],
                      "emotionMood": "原著氛围情绪",
                      "shotAngle": "EYE_LEVEL|HIGH_ANGLE|LOW_ANGLE|POV|DETAIL_INSERT",
                      "panelRhythm": "COMPACT_BEAT|STANDARD|LONG_EMOTION|FULL_BLEED_HERO",
                      "lightingPreset": "AUTO|TOPTOON_SOFT_GLOW|DARK_ROOM_RIM|CURTAIN_BACKLIGHT|FLUSHED_CLOSEUP",
                      "twoShotStaging": "NONE|OVER_DOMINANT|WALL_PIN|BACK_HUG|FACE_TO_FACE_CLOSE",
                      "dominantCharacterId": "主导角色名",
                      "spatialAnchor": "AUTO|DOMINANT_TOP_RECEPTIVE_BOTTOM|DOMINANT_LEFT_RECEPTIVE_RIGHT|DOMINANT_RIGHT_RECEPTIVE_LEFT|DOMINANT_BACK_RECEPTIVE_FRONT",
                      "heightContrast": "AUTO|TALL_DOMINANT_PETITE_RECEPTIVE|MODERATE_CONTRAST|EQUAL_EYE_LEVEL",
                      "wardrobeState": "NEAT|SLIGHTLY_LOOSE|DISHEVELED_FLUSHED|HEAVY_TENSION|OUTERWEAR_REMOVED|INNERWEAR_HALF_OFF|FULLY_UNDRESSED_DRAPED|FULLY_UNDRESSED",
                      "characterWardrobeStates": {"角色名": "着装阶段枚举"},
                      "microExpression": "NONE|RESTRAINED_BLUSH|WATERY_UNFOCUSED|BITING_LIP_TENSE|SWEAT_FLUSHED_BREATH|AFTERGLOW_SOFT",
                      "detailInsertFocus": "NONE|HANDS_WRIST_GRIP|NECK_COLLARBONE|WAIST_FABRIC_DRAPE|SHOES_FLOOR_PROPS",
                      "triadLayering": "NONE|FOREGROUND_INTIMATE_BG_OBLIVIOUS|DOORWAY_EAVESDROP|UNDER_TABLE_COVERT",
                      "gutterTransition": "DEFAULT|COMPACT|BREATHING_WHITE|SILENT_PAUSE_WHITE|FADE_TO_DARK|DARK_SOLID|FADE_FROM_DARK|SOFT_MIST_FLASHBACK",
                      "gutterHeightMultiplier": 1.0,
                      "compositeLayout": "NONE|INSET_BOTTOM_RIGHT|INSET_BOTTOM_LEFT|SPLIT_VERTICAL_LR|DIAGONAL_SPLIT_LR",
                      "insetFocusPrompt": "画中画副格特写描述",
                      "actionBeat": "NONE|ANTICIPATION|CONTACT|PEAK|AFTERGLOW",
                      "eyeLine": "NONE|LOOKING_LEFT|LOOKING_RIGHT|LOOKING_UP|LOOKING_DOWN|EYE_CONTACT_LOCKED|AVERTED_SHY",
                      "poseTemplateTag": "姿势标签",
                      "bubbleStyle": "STANDARD|WHISPER_FLOATING|MONOLOGUE_GRADIENT|TREMBLING_EMOTION",
                      "povMode": "NONE|FIRST_PERSON_SUBJECTIVE|OVER_SHOULDER_INTIMATE|THIRD_PERSON_OBSERVER",
                      "sfxText": "扑通|哈啊…",
                      "innerMonologue": "角色心声独白"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val userPrompt = """
            作品名：《${project.title}》
            题材：${project.genre.label}
            画幅：${aspect.displayName}
            视觉风格：${project.visualStyle.ifBlank { "沿用原著设定" }}
            核心梗概：${project.logline}
            待改编章节号：第 $nextEpisodeNumber 章
            上章标题：${latestEpisode?.title.orEmpty()}
            上章梗概：${latestEpisode?.synopsis.orEmpty()}
            上章章末余韵(hookEnding)：${latestEpisode?.hookEnding.orEmpty()}
            累计剧情记忆(storyMemorySummary)：${latestMemorySummary.ifBlank { "无" }}
            近期章节脉络：
            $prevHistoryBlock
            $lastShotBlock
            角色与当前造型状态(outfitState)：
            $characterContext
            已有场景库：
            $sceneContext
            请严格承接上章剧情脉络与视觉连续性，输出第 $nextEpisodeNumber 章约 $resolvedShotCount 个漫画分镜与更新后的 storyMemorySummary。
        """.trimIndent()

        val body = scriptRequestBody(config, maxTokens = scriptMaxTokensForTarget(resolvedShotCount)) {
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", userPrompt)
                })
            })
        }.toString()

        val (bundle) = storyboardResponse(project.id, budgetGate, config, endpoint, body, "连载续写")
        val targetEpItem = bundle.episodes.single()

        val updatedMemory = targetEpItem.storyMemorySummary.trim()
            .ifBlank { bundle.storyMemorySummary.trim() }
            .let { if (it.isBlank()) "" else NovelHandoff.memory(latestMemorySummary, it) }
            .ifBlank {
                buildUpdatedMemorySummary(
                    previousMemory = latestMemorySummary,
                    episodeNumber = nextEpisodeNumber,
                    title = targetEpItem.title,
                    synopsis = targetEpItem.synopsis,
                    hookEnding = targetEpItem.hookEnding
                )
            }

        val normalizedBundle = bundle.copy(
            episodes = listOf(
                targetEpItem.copy(
                    episodeNumber = nextEpisodeNumber,
                    storyMemorySummary = updatedMemory
                )
            ),
            storyMemorySummary = updatedMemory
        )

        val mapped = mapBundleToDomain(
            projectId = project.id,
            existingCharacters = characters,
            existingScenes = scenes,
            defaultProviderId = project.defaultProviderId,
            bundle = normalizedBundle,
            usedRemote = true,
            note = "已通过 ${config.modelName} 续写第${nextEpisodeNumber}集 AI 分镜"
        )
        val mappedEpisode = mapped.episodes.first().copy(
            episodeNumber = nextEpisodeNumber,
            storyMemorySummary = updatedMemory,
            sourceNovelText = trimmedSourceNovel.ifBlank { mapped.episodes.first().sourceNovelText }
        )
        return GeneratedScriptResult(
            episode = mappedEpisode,
            shots = mapped.shots.map { it.copy(episodeId = mappedEpisode.id) },
            storyMemorySummary = updatedMemory,
            usedRemoteLlm = true,
            note = mapped.note,
            characters = mapped.characters,
            scenes = mapped.scenes,
            shotExtraBubblesByShotId = mapped.shotExtraBubblesByShotId,
            shotDirectionHintsByShotId = mapped.shotDirectionHintsByShotId
        )
    }

    suspend fun splitNovelIntoEpisodes(
        config: LlmModelConfig,
        project: DramaProject,
        novelText: String,
        targetEpisodeCount: Int = 3,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        firstEpisodeNumber: Int = 1,
        previousChapterSummary: String = "",
        targetShotCount: Int = 0,
        mode: ChapterScriptMode = ChapterScriptMode.LOCKED,
        tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        arcContextBlock: String = ""
    ): List<GeneratedScriptResult> {
        val trimmedNovel = novelText.trim()
        if (trimmedNovel.isEmpty()) {
            throw IllegalArgumentException("请输入需要拆解的小说或剧本正文")
        }
        val count = targetEpisodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)

        // The exact same source slices drive the prompts, offline adaptation and stored episodes.
        val segments = segmentNovelText(novelText, count)
        require(segments.size == count) { "原文无法安全拆成 $count 章，请减少章数或补充正文" }
        suspend fun adaptSegments(): List<GeneratedScriptResult> {
            val results = mutableListOf<GeneratedScriptResult>()
            var accumulatedCharacters = characters
            var accumulatedScenes = scenes
            var runningMemory = previousChapterSummary
            var carriedWardrobe = WardrobeDishevelment.NEAT
            var carriedCharWardrobes: Map<String, WardrobeDishevelment> = emptyMap()
            segments.forEachIndexed { idx, segment ->
                val epNum = firstEpisodeNumber + idx
                val adapted = adaptNovelChapterFaithfully(
                    config = config,
                    project = project,
                    chapterNumber = epNum,
                    chapterTitle = extractFaithfulSegmentTitle(segment, epNum),
                    chapterText = segment,
                    existingCharacters = accumulatedCharacters,
                    existingScenes = accumulatedScenes,
                    previousChapterSummary = runningMemory,
                    targetShotCount = targetShotCount,
                    budgetGate = budgetGate,
                    arcContextBlock = arcContextBlock,
                    mode = mode,
                    tensionArcPreset = tensionArcPreset,
                    relationshipContext = relationshipContext,
                    characterVoiceContext = characterVoiceContext,
                    cloudSafetyTier = cloudSafetyTier,
                    initialWardrobe = carriedWardrobe,
                    initialCharWardrobes = carriedCharWardrobes
                )
                val previousById = accumulatedCharacters.associateBy { it.id }
                accumulatedCharacters = mergeScriptCharacters(accumulatedCharacters, adapted.characters)
                val changedCharacters = accumulatedCharacters.filter { previousById[it.id] != it }
                val newScenes = adapted.scenes.filter { sc ->
                    accumulatedScenes.none { it.id == sc.id }
                }
                accumulatedScenes = accumulatedScenes + newScenes
                runningMemory = adapted.storyMemorySummary.ifBlank { runningMemory }
                val (nextWardrobe, nextCharWardrobes) = resolveChronologicalWardrobeState(
                    chunkText = segment,
                    chunkShots = adapted.shots,
                    directionHintsByShotId = adapted.shotDirectionHintsByShotId,
                    characters = accumulatedCharacters,
                    prevWardrobe = carriedWardrobe,
                    prevCharWardrobes = carriedCharWardrobes
                )
                carriedWardrobe = nextWardrobe
                carriedCharWardrobes = nextCharWardrobes
                results.add(
                    adapted.copy(
                        episode = adapted.episode.copy(
                            episodeNumber = epNum,
                            sourceNovelText = segment
                        ),
                        characters = changedCharacters,
                        scenes = newScenes
                    )
                )
            }
            return results
        }
        if (mode == ChapterScriptMode.LOCAL || config.apiKey.isBlank() || config.baseUrl.isBlank()) return adaptSegments()
        val extraKeyParts = buildList {
            if (mode != ChapterScriptMode.LOCKED) add("mode=${mode.name}")
            if (tensionArcPreset != WebtoonTensionArcPreset.AUTO) add("arc=${tensionArcPreset.name}")
            if (relationshipContext.isNotBlank()) add("rel=${relationshipContext.trim()}")
            if (characterVoiceContext.isNotBlank()) add("voice=${characterVoiceContext.trim()}")
            val targetAgnesImage = currentCoroutineContext()[ScriptImageModelTarget]?.targetAgnesImage == true
            if (targetAgnesImage) add("agnes=1") else if (cloudSafetyTier != null) add("safety=${cloudSafetyTier.name}")
            if (arcContextBlock.isNotBlank()) add("arcCtx=${arcContextBlock.trim()}")
        }
        val keyInputs = buildList {
            add(config.baseUrl)
            add(config.modelName)
            add(config.temperature.toString())
            add(count.toString())
            add(trimmedNovel)
            add(firstEpisodeNumber.toString())
            add(previousChapterSummary)
            addAll(extraKeyParts)
        }.toTypedArray()
        return checkpoints.resume("novel", project.id, *keyInputs) { adaptSegments() }
    }

    private fun buildChapterCheckpointExtraDigestParts(
        tensionArcPreset: WebtoonTensionArcPreset,
        relationshipContext: String,
        characterVoiceContext: String,
        targetAgnesImage: Boolean,
        cloudSafetyTier: WebtoonCloudSafetyTier?,
        initialWardrobe: WardrobeDishevelment,
        initialCharWardrobes: Map<String, WardrobeDishevelment>
    ): List<String> = buildList {
        if (tensionArcPreset != WebtoonTensionArcPreset.AUTO) add("arc=${tensionArcPreset.name}")
        if (relationshipContext.isNotBlank()) add("rel=${relationshipContext.trim()}")
        if (characterVoiceContext.isNotBlank()) add("voice=${characterVoiceContext.trim()}")
        if (targetAgnesImage) add("agnes=1") else if (cloudSafetyTier != null) add("safety=${cloudSafetyTier.name}")
        if (initialWardrobe != WardrobeDishevelment.NEAT) add("wardrobe=${initialWardrobe.name}")
        if (initialCharWardrobes.isNotEmpty()) {
            add("charWardrobes=${initialCharWardrobes.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value.name}" }}")
        }
    }

    suspend fun adaptNovelChapterFaithfully(
        config: LlmModelConfig,
        project: DramaProject,
        chapterNumber: Int,
        chapterTitle: String,
        chapterText: String,
        existingCharacters: List<CharacterAsset> = emptyList(),
        existingScenes: List<SceneAsset> = emptyList(),
        previousChapterSummary: String = "",
        targetShotCount: Int = 8,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        arcContextBlock: String = "",
        continuityDirectiveBlock: String = "",
        mode: ChapterScriptMode = ChapterScriptMode.LOCKED,
        tensionArcPreset: WebtoonTensionArcPreset = WebtoonTensionArcPreset.AUTO,
        relationshipContext: String = "",
        characterVoiceContext: String = "",
        cloudSafetyTier: WebtoonCloudSafetyTier? = null,
        initialWardrobe: WardrobeDishevelment = WardrobeDishevelment.NEAT,
        initialCharWardrobes: Map<String, WardrobeDishevelment> = emptyMap()
    ): GeneratedScriptBundle {
        val remote = mode != ChapterScriptMode.LOCAL && config.apiKey.isNotBlank() && config.baseUrl.isNotBlank()
        val trimmedChapter = chapterText.trim()
        if (trimmedChapter.isEmpty()) {
            throw IllegalArgumentException("章节原文不能为空")
        }
        val safeChapterNumber = chapterNumber.coerceAtLeast(1)
        val safeShotCount = if (targetShotCount <= 0) {
            computeDynamicShotCount(trimmedChapter.length)
        } else {
            targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
        }
        val resolvedTitle = chapterTitle.trim().ifBlank { "第${safeChapterNumber}章" }

        // Even a single chunk can lead to more paid requests when a truncated tail is continued.
        suspend fun withCheckpoint(work: suspend () -> GeneratedScriptBundle): GeneratedScriptBundle {
            if (!remote) return work()
            val extraDigestParts = buildChapterCheckpointExtraDigestParts(
                tensionArcPreset = tensionArcPreset,
                relationshipContext = relationshipContext,
                characterVoiceContext = characterVoiceContext,
                targetAgnesImage = currentCoroutineContext()[ScriptImageModelTarget]?.targetAgnesImage == true,
                cloudSafetyTier = cloudSafetyTier,
                initialWardrobe = initialWardrobe,
                initialCharWardrobes = initialCharWardrobes
            )
            val inputs = buildList {
                add(config.baseUrl)
                add(config.modelName)
                add(config.temperature.toString())
                add(safeChapterNumber.toString())
                add(resolvedTitle)
                add(safeShotCount.toString())
                add(previousChapterSummary)
                add(arcContextBlock)
                add(continuityDirectiveBlock)
                add(project.storyBibleNotes)
                add(trimmedChapter)
                addAll(extraDigestParts)
            }.toTypedArray()
            return checkpoints.resume(
                if (mode == ChapterScriptMode.LOCKED) "chapter" else "chapter-${mode.name}",
                project.id,
                *inputs,
                work = work
            )
        }

        val (chunkThreshold, maxChunkChars) = resolveChunkThresholdsForModel(config.modelName)
        if (trimmedChapter.length > chunkThreshold) {
            val chunks = NovelSegments.chunks(chapterText, maxChunkChars, keepWhitespace = true)
            require(chunks.joinToString("") == chapterText) { "章节分段未能完整保留原文" }
            require(!remote || chunks.all { it.length <= MAX_REMOTE_NOVEL_CHARS }) { "单段对白过长，请先将正文分段" }
            if (chunks.size > 1) {
                return withCheckpoint {
                    adaptLongChapterInChunks(
                        config = config,
                        project = project,
                        chapterNumber = safeChapterNumber,
                        chapterTitle = resolvedTitle,
                        fullChapterText = chapterText,
                        mode = mode,
                        chunks = chunks,
                        existingCharacters = existingCharacters,
                        existingScenes = existingScenes,
                        previousChapterSummary = previousChapterSummary,
                        arcContextBlock = arcContextBlock,
                        continuityDirectiveBlock = continuityDirectiveBlock,
                        targetShotCount = if (targetShotCount <= 0) maxOf(safeShotCount, chunks.size) else safeShotCount,
                        budgetGate = budgetGate,
                        tensionArcPreset = tensionArcPreset,
                        relationshipContext = relationshipContext,
                        characterVoiceContext = characterVoiceContext,
                        cloudSafetyTier = cloudSafetyTier,
                        initialWardrobe = initialWardrobe,
                        initialCharWardrobes = initialCharWardrobes
                    )
                }
            }
        }

        val (previousPinned, previousMemory) = splitPinnedDirectivesFromSummary(previousChapterSummary)
        val combinedSingleChunkContext = buildPinnedAndRollingContext(
            pinnedDirectives = combinePinnedDirectives(arcContextBlock, continuityDirectiveBlock, previousPinned),
            rollingMemory = NovelHandoff.memory(previousMemory, limit = SCRIPT_MEMORY_WINDOW_LIMIT),
            tailSummary = ""
        )

        if (!remote) {
            return buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = chapterText,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = combinedSingleChunkContext,
                targetShotCount = safeShotCount,
                note = "第${safeChapterNumber}章已生成本地无损草稿，待核对分镜与说话人"
            )
        }

        return withCheckpoint {
            adaptSingleChapterChunkRemote(
                config = config,
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = chapterText,
                mode = mode,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = combinedSingleChunkContext,
                targetShotCount = safeShotCount,
                budgetGate = budgetGate,
                tensionArcPreset = tensionArcPreset,
                relationshipContext = relationshipContext,
                characterVoiceContext = characterVoiceContext,
                cloudSafetyTier = cloudSafetyTier,
                prevWardrobe = initialWardrobe,
                prevCharWardrobes = initialCharWardrobes
            )
        }
    }

    fun splitLongChapterIntoChunks(
        text: String,
        maxChunkChars: Int = DEFAULT_LONG_CHAPTER_CHUNK_CHARS
    ): List<String> {
        if (text.isBlank()) return emptyList()
        return NovelSegments.chunks(text, maxChunkChars.coerceAtLeast(100))
    }


    @Serializable
    data class StoryBibleCharacterEntry(
        val name: String = "",
        val aliases: List<String> = emptyList(),
        val roleTag: String = "",
        val tier: String = "",
        val isNamedIndividual: Boolean = true,
        val staticAppearance: String = "",
        val dynamicWardrobe: String = "",
        val personalityOrRelation: String = "",
        val evidenceQuote: String = ""
    )

    @Serializable
    data class StoryBibleSceneEntry(
        val name: String = "",
        val environmentPrompt: String = "",
        val lightingStyle: String = ""
    )

    @Serializable
    internal data class StoryBibleJsonPayload(
        val worldSummary: String = "",
        val mainPlot: String = "",
        val keyObjects: List<String> = emptyList(),
        val newCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val updatedCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val characters: List<StoryBibleCharacterEntry> = emptyList(),
        val scenes: List<StoryBibleSceneEntry> = emptyList()
    )

    data class StoryBibleExtraction(
        val text: String,
        val names: List<String>,
        val local: Boolean,
        val newCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val updatedCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val scenes: List<StoryBibleSceneEntry> = emptyList()
    )


    internal fun buildFaithfulOfflineChapterBundle(
        project: DramaProject,
        chapterNumber: Int,
        chapterTitle: String,
        chapterText: String,
        existingCharacters: List<CharacterAsset>,
        existingScenes: List<SceneAsset>,
        previousChapterSummary: String = "",
        targetShotCount: Int = 8,
        note: String = "未配置编剧大模型 Key，已使用原著忠实本地拆解引擎生成分镜"
    ): GeneratedScriptBundle = buildFaithfulOfflineChapterBundleImpl(project = project, chapterNumber = chapterNumber, chapterTitle = chapterTitle, chapterText = chapterText, existingCharacters = existingCharacters, existingScenes = existingScenes, previousChapterSummary = previousChapterSummary, targetShotCount = targetShotCount, note = note)

    suspend fun extractStoryBible(
        config: LlmModelConfig,
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): Result<String> = extractStoryBibleImpl(config = config, title = title, genre = genre, sampledNovelText = sampledNovelText, budgetGate = budgetGate)

    suspend fun extractStoryBibleWithNames(
        config: LlmModelConfig?,
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        sourceText: String,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        existingCharacters: List<CharacterAsset> = emptyList()
    ): Result<StoryBibleExtraction> = extractStoryBibleWithNamesImpl(config = config, title = title, genre = genre, sampledNovelText = sampledNovelText, sourceText = sourceText, budgetGate = budgetGate, existingCharacters = existingCharacters)

    fun localStoryExcerpt(text: String): String = localStoryExcerptImpl(text = text)

    internal fun stripReasoningThinkBlocks(raw: String): String = stripReasoningThinkBlocksImpl(raw = raw)

    fun extractJsonPayloadWithStatus(raw: String): ExtractedJsonPayload = extractJsonPayloadWithStatusImpl(raw = raw)

    fun extractJsonPayload(raw: String): String = extractJsonPayloadImpl(raw = raw)

    fun resolveShotCharacterIds(
        characterName: String,
        visualPrompt: String,
        characters: List<CharacterAsset>,
        dialogue: String = "",
        narration: String = ""
    ): List<String> = resolveShotCharacterIdsImpl(characterName = characterName, visualPrompt = visualPrompt, characters = characters, dialogue = dialogue, narration = narration)

    fun buildStructuredOfflineScript(
        projectId: String,
        title: String,
        genre: DramaGenre,
        premise: String,
        characters: List<CharacterAsset>,
        episodeCount: Int,
        shotsPerEpisode: Int,
        defaultProviderId: String,
        note: String,
        aspectRatio: String = ComicAspectRatio.PORTRAIT_3_4.ratio,
        visualStyle: String = ""
    ): ScriptGenerationOutput = buildStructuredOfflineScriptImpl(projectId = projectId, title = title, genre = genre, premise = premise, characters = characters, episodeCount = episodeCount, shotsPerEpisode = shotsPerEpisode, defaultProviderId = defaultProviderId, note = note, aspectRatio = aspectRatio, visualStyle = visualStyle)

    suspend fun repairMissingFidelityDialogues(
        config: LlmModelConfig,
        project: DramaProject,
        episode: Episode,
        existingShots: List<StoryboardShot>,
        missingDialogues: List<String>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        lockedShotIds: Set<String> = emptySet(),
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): List<FidelityDialoguePatch> = repairMissingFidelityDialoguesImpl(config = config, project = project, episode = episode, existingShots = existingShots, missingDialogues = missingDialogues, characters = characters, scenes = scenes, lockedShotIds = lockedShotIds, budgetGate = budgetGate)

    fun sanitizeFidelityPatches(
        rawPatches: List<FidelityDialoguePatch>,
        orderedShots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        lockedShotIds: Set<String>,
        candidates: List<DialogueCheck>,
        episodeId: String
    ): List<FidelityDialoguePatch> = sanitizeFidelityPatchesImpl(rawPatches = rawPatches, orderedShots = orderedShots, characters = characters, lockedShotIds = lockedShotIds, candidates = candidates, episodeId = episodeId)

    fun buildDeterministicFidelityPatches(
        episode: Episode,
        orderedShots: List<StoryboardShot>,
        missingDialogues: List<String>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        lockedShotIds: Set<String>
    ): List<FidelityDialoguePatch> = buildDeterministicFidelityPatchesImpl(episode = episode, orderedShots = orderedShots, missingDialogues = missingDialogues, characters = characters, scenes = scenes, lockedShotIds = lockedShotIds)

    companion object {
        internal const val PANEL_RULES = "遵循项目画幅与视觉风格，每格定格一个动作或表情，保持视线方向和前后空间一致。用 WS 建立环境，MS/OTS 交代人物关系，CU/ECU 突出情绪。visualPrompt 仅写画面可见主体、动作、手眼微细节、景别、光影与场景；严禁将抽象情绪词（如绝望/心动/压抑/复杂）、文学比喻、对话引文或纯心理活动写入 visualPrompt，心理内容仅写入 innerMonologue（非空才输出该键），不要混入客观 narration。"
        private const val TOPTOON_PACING_AND_DUAL_SPEAKER_RULES = ToptoonScriptRules.PACING_AND_DUAL_SPEAKER_RULES
        internal val logger: Logger = Logger.getLogger(LlmScriptGenerator::class.java.name)
        fun parseShotDirectionHint(
            item: GeneratedShotItem,
            characters: List<CharacterAsset> = emptyList()
        ): ShotImageSettings? {
            val angle = item.cameraAngle.ifBlank { item.shotAngle }.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { ShotCameraAngle.valueOf(it) }.getOrNull() }
            val rhythm = item.panelRhythm.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonPanelRhythm.valueOf(it) }.getOrNull() }
            val lighting = item.lightingPreset.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonLightingPreset.valueOf(it) }.getOrNull() }
            val staging = item.twoShotStaging.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { TwoShotStaging.valueOf(it) }.getOrNull() }
            val spatial = item.spatialAnchor.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { TwoShotSpatialAnchor.valueOf(it) }.getOrNull() }
            val height = item.heightContrast.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { TwoShotHeightContrast.valueOf(it) }.getOrNull() }
            val wardrobe = item.wardrobeState.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WardrobeDishevelment.valueOf(it) }.getOrNull() }
            val bubble = item.bubbleStyle.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonBubbleStyle.valueOf(it) }.getOrNull() }
            val pov = item.povMode.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { ShotPovMode.valueOf(it) }.getOrNull() }
            val micro = item.microExpression.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonMicroExpression.valueOf(it) }.getOrNull() }
            val detailFocus = item.detailInsertFocus.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { DetailInsertFocus.valueOf(it) }.getOrNull() }
            val triad = item.triadLayering.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { TriadSceneLayering.valueOf(it) }.getOrNull() }
            val gutter = item.gutterTransition.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonGutterTransition.valueOf(it) }.getOrNull() }
            val gutterMult = item.gutterHeightMultiplier.takeIf { it.isFinite() && kotlin.math.abs(it - 1.0f) > 0.01f }
                ?.coerceIn(0.25f, 5.0f)
            val composite = item.compositeLayout.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonCompositeLayout.valueOf(it) }.getOrNull() }
            val insetFocus = item.insetFocusPrompt.trim()
            val action = item.actionBeat.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonActionBeat.valueOf(it) }.getOrNull() }
            val eye = item.eyeLine.trim().uppercase().takeIf { it.isNotEmpty() }
                ?.let { runCatching { WebtoonEyeLine.valueOf(it) }.getOrNull() }
            val poseTag = item.poseTemplateTag.trim()
            val rawDominant = item.dominantCharacterId.trim()
            val resolvedDominant = if (rawDominant.isEmpty()) "" else {
                characters.firstOrNull { char ->
                    char.id.equals(rawDominant, ignoreCase = true) ||
                        char.name.trim().equals(rawDominant, ignoreCase = true) ||
                        char.aliases.any { it.trim().equals(rawDominant, ignoreCase = true) }
                }?.id ?: rawDominant
            }
            val sfx = item.sfxText.trim()
            val monologue = item.innerMonologue.trim()
            val perCharWardrobe = linkedMapOf<String, WardrobeDishevelment>()
            item.characterWardrobeStates.forEach { (rawKey, rawState) ->
                val cleanKey = rawKey.trim()
                val parsedState = runCatching {
                    WardrobeDishevelment.valueOf(rawState.trim().uppercase())
                }.getOrNull() ?: return@forEach
                if (cleanKey.isEmpty()) return@forEach
                val matchedChar = characters.firstOrNull { char ->
                    char.id.equals(cleanKey, ignoreCase = true) ||
                        char.name.trim().equals(cleanKey, ignoreCase = true) ||
                        char.aliases.any { it.trim().equals(cleanKey, ignoreCase = true) }
                }
                perCharWardrobe[matchedChar?.id ?: cleanKey] = parsedState
            }
            if (angle == null && rhythm == null && lighting == null && staging == null && spatial == null &&
                height == null && wardrobe == null && bubble == null && pov == null && micro == null &&
                detailFocus == null && triad == null && gutter == null && gutterMult == null &&
                composite == null && insetFocus.isEmpty() && action == null && eye == null &&
                poseTag.isEmpty() && resolvedDominant.isEmpty() && sfx.isEmpty() &&
                monologue.isEmpty() && perCharWardrobe.isEmpty()
            ) {
                return null
            }
            return ShotImageSettings(
                cameraAngle = angle ?: ShotCameraAngle.EYE_LEVEL,
                panelRhythm = rhythm ?: WebtoonPanelRhythm.STANDARD,
                lightingPreset = lighting ?: WebtoonLightingPreset.AUTO,
                twoShotStaging = staging ?: TwoShotStaging.NONE,
                dominantCharacterId = resolvedDominant,
                spatialAnchor = spatial ?: TwoShotSpatialAnchor.AUTO,
                heightContrast = height ?: TwoShotHeightContrast.AUTO,
                wardrobeState = wardrobe ?: WardrobeDishevelment.NEAT,
                characterWardrobeStates = perCharWardrobe,
                bubbleStyle = bubble ?: WebtoonBubbleStyle.STANDARD,
                sfxText = sfx,
                innerMonologue = monologue,
                povMode = pov ?: ShotPovMode.NONE,
                microExpression = micro ?: WebtoonMicroExpression.NONE,
                detailInsertFocus = detailFocus ?: DetailInsertFocus.NONE,
                triadLayering = triad ?: TriadSceneLayering.NONE,
                gutterTransition = gutter ?: WebtoonGutterTransition.DEFAULT,
                gutterHeightMultiplier = gutterMult ?: 1.0f,
                compositeLayout = composite ?: WebtoonCompositeLayout.NONE,
                insetFocusPrompt = insetFocus,
                actionBeat = action ?: WebtoonActionBeat.NONE,
                eyeLine = eye ?: WebtoonEyeLine.NONE,
                poseTemplateTag = poseTag
            )
        }
        internal const val MAX_REMOTE_NOVEL_CHARS = 24_000
        internal const val MAX_STORY_BIBLE_SAMPLE_CHARS = 20_000
        internal const val DEFAULT_LLM_MAX_TOKENS = 8_192
        internal const val MAX_LLM_OUTPUT_TOKENS = 32_768
        internal const val SCRIPT_MEMORY_WINDOW_LIMIT = 2_800
        internal const val MAX_CHUNK_HANDOFF_TAIL_CHARS = 800
        internal const val MAX_EPISODES_PER_REQUEST = 120
        const val MAX_SHOTS_PER_CHAPTER = 120
        internal val CHARACTER_NAME_DELIMITER_REGEX = Regex("""[,，、/|+&;；\s()（）\[\]【】]+""")
        internal val STORY_BIBLE_QUOTE_STRIP_REGEX = Regex("""[\s“”"'‘’「」『』，,。！？!?；;：:、…—\-·•・()]+""")
        internal val STORY_BIBLE_INVALID_NAMES = setOf(
            "未提及", "无", "暂无", "未知", "主角", "配角", "龙套", "路人", "旁白", "画外音", "人物"
        )
        private val LOCAL_BIBLE_STOPWORDS = setOf(
            "忽然", "突然", "顿时", "此时", "此刻", "片刻", "众人", "所有人", "人们", "大家",
            "声音", "目光", "脸色", "嘴角", "眉头", "眼神", "脚步", "身影", "话音", "空气"
        )
        internal const val MAX_TAIL_CONTINUATION_ROUNDS = 3
        private const val SCRIPT_MAX_RETRIES = 2
        private const val SCRIPT_BASE_BACKOFF_MS = 800L
        private const val SCRIPT_MAX_BACKOFF_MS = 20_000L
        private val FATAL_PROVIDER_AUTH_CODES = setOf(401, 402, 403)
        internal const val LONG_CHAPTER_CHUNK_THRESHOLD = 2000
        internal const val DEFAULT_LONG_CHAPTER_CHUNK_CHARS = 1900
        internal val DEFAULT_CHARACTER_COLORS = listOf(
            0xFFFFB800L,
            0xFFEC4899L,
            0xFF06B6D4L,
            0xFF8B5CF6L,
            0xFFEA580CL
        )
    }
}
