package com.huangguo.drama.data.remote
import com.huangguo.drama.domain.model.ComicAspectRatio

import com.huangguo.drama.domain.DialogueCheck
import com.huangguo.drama.domain.DialogueStatus
import com.huangguo.drama.domain.NovelFidelityChecker
import com.huangguo.drama.domain.NovelCharacterNameExtractor

import com.huangguo.drama.data.ScriptRequestBudget
import com.huangguo.drama.data.estimateModelRequestCny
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
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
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

object FlexibleIntSerializer : KSerializer<Int> {
    private val NUMBER_TOKEN_REGEX = Regex("-?\\d+(?:\\.\\d+)?")

    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("com.huangguo.drama.data.remote.FlexibleInt", PrimitiveKind.INT)

    override fun serialize(encoder: Encoder, value: Int) {
        encoder.encodeInt(value)
    }

    override fun deserialize(decoder: Decoder): Int {
        if (decoder is JsonDecoder) {
            val element = decoder.decodeJsonElement()
            if (element is JsonPrimitive) {
                element.intOrNull?.let { return it }
                element.doubleOrNull?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
                val raw = element.content.trim()
                raw.toIntOrNull()?.let { return it }
                raw.toDoubleOrNull()?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
                NUMBER_TOKEN_REGEX.find(raw)?.value?.toDoubleOrNull()?.let { d ->
                    if (d.isFinite()) return round(d).toInt()
                }
            }
            return 0
        }
        return decoder.decodeInt()
    }
}

@Serializable
data class GeneratedCharacterItem(
    val name: String,
    val roleTag: String = "配角",
    val appearancePrompt: String = "",
    val wardrobePrompt: String = "",
    val aliases: List<String> = emptyList(),
    val roleTier: String = ""
)

@Serializable
data class GeneratedSceneItem(
    val name: String,
    val environmentPrompt: String = "",
    val lightingStyle: String = "场景光影"
)

@Serializable
data class GeneratedStoryboardBundle(
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    val episodes: List<GeneratedEpisodeItem> = emptyList(),
    val storyMemorySummary: String = ""
)

@Serializable
data class GeneratedEpisodeItem(
    @Serializable(with = FlexibleIntSerializer::class)
    val episodeNumber: Int = 0,
    val title: String = "",
    val synopsis: String = "",
    val hookEnding: String = "",
    val storyMemorySummary: String = "",
    val shots: List<GeneratedShotItem> = emptyList()
)

@Serializable
data class GeneratedShotItem(
    val scale: String = "MS",
    val characterName: String = "",
    val sceneName: String = "",
    val visualPrompt: String = "",
    val dialogue: String = "",
    val narration: String = "",
    val emotionMood: String = "沉静叙事"
)

data class ScriptGenerationOutput(
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val usedRemoteLlm: Boolean,
    val note: String,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList()
)

data class GeneratedScriptResult(
    val episode: Episode,
    val shots: List<StoryboardShot>,
    val storyMemorySummary: String,
    val usedRemoteLlm: Boolean,
    val note: String,
    val characters: List<CharacterAsset> = emptyList(),
    val scenes: List<SceneAsset> = emptyList()
)

typealias GeneratedScriptBundle = GeneratedScriptResult

@Serializable
data class SplitNovelEpisodeItem(
    @Serializable(with = FlexibleIntSerializer::class)
    val episodeNumber: Int = 0,
    val episodeTitle: String = "",
    val title: String = "",
    val episodeSynopsis: String = "",
    val synopsis: String = "",
    val hookEnding: String = "",
    val storyMemorySummary: String = "",
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    val shots: List<GeneratedShotItem> = emptyList()
)

@Serializable
data class SplitNovelBundle(
    val episodes: List<SplitNovelEpisodeItem> = emptyList(),
    val characters: List<GeneratedCharacterItem> = emptyList(),
    val scenes: List<GeneratedSceneItem> = emptyList(),
    val storyMemorySummary: String = ""
)

@Serializable
data class FidelityDialoguePatch(
    val action: String,
    val targetShotId: String,
    val dialogue: String = "",
    val visualPrompt: String = "",
    val narration: String = "",
    val characterIds: List<String> = emptyList(),
    val sourceStart: Int? = null,
    val episodeId: String? = null
)

@Serializable
private data class FidelityDialoguePatchEnvelope(
    val patches: List<FidelityDialoguePatch> = emptyList()
)

class LlmScriptGenerator(
    private val support: HttpAdapterSupport,
    private val circuitBreaker: ProviderCircuitBreaker? = null
) {
    private val checkpoints = ChapterCheckpoints()
    var defaultBudgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null

    internal suspend fun clearCheckpointsForProject(rootDir: java.io.File?, projectId: String) {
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
            } else putOpenAiGenerationOptions(profile)
            messages()
        }.toString()
    }

    /**
     * Wire protocol of a script request: the bound slot profile when the request runs inside the
     * agent execution context, otherwise what the configured base URL actually speaks.
     */
    private suspend fun scriptProtocolFor(config: LlmModelConfig): ScriptChatProtocol {
        val execution = currentCoroutineContext()[AgentExecutionConfig]
        val profile = execution?.let { bound -> bound.scriptProfile?.takeIf { bound.script == config } }
        return scriptChatProtocol(profile?.providerKind ?: inferLlmProviderKind(config.baseUrl, config.providerKindId))
    }

    private suspend fun scriptEndpoint(config: LlmModelConfig): String =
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
    private fun Throwable.isFatalProviderAuthFailure(): Boolean =
        this is AdapterException && httpCode in FATAL_PROVIDER_AUTH_CODES

    private suspend fun postScriptRequest(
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
        val doPost: suspend () -> HttpCallResult = {
            if (rpmLimit > 0) {
                ProviderRpmLimiter.shared.acquire(rpmBucket, rpmLimit)
            }
            if (protocol == ScriptChatProtocol.OPENAI || protocol == ScriptChatProtocol.ANTHROPIC) {
                support.postJsonSseAssembled(endpoint, requestBody, headers, protocol)
            } else {
                support.postJson(endpoint, requestBody, headers)
            }
        }
        val send: suspend () -> HttpCallResult = {
            // One permit and one billing reservation cover every attempt of this request.
            circuitBreaker.withProviderRequest(providerId, support) {
                var resp = doPost()
                var attempt = 0
                while ((resp.code == 429 || resp.code == 503) && attempt < SCRIPT_MAX_RETRIES) {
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

    // Keep rejecting prose markers like [编剧提示], but accept complete model JSON with trailing commas.
    @OptIn(ExperimentalSerializationApi::class)

    private fun safeFailure(error: Exception, apiKey: String, limit: Int = 60): String =
        SecretRedactor.redactKnown(error.message ?: error.javaClass.simpleName, apiKey).take(limit)

    private fun panelFraming(aspect: ComicAspectRatio, visualStyle: String): String =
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
        visualStyle: String = ""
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

        return try {
            val endpoint = scriptEndpoint(llmConfig)
            val isNovelAdaptationMode = premise.length >= NOVEL_ADAPTATION_MIN_LENGTH
            val charSummary = if (characters.isEmpty()) {
                "请严格从原文/梗概中提取真实出场人物，严禁杜撰不存在的角色"
            } else {
                characters.joinToString("；") { "${it.name}(${it.roleTag}): ${it.appearancePrompt}" }
            }

            val adaptationRuleBlock = if (isNovelAdaptationMode) {
                """
                【长篇原著严格忠实改编模式已启用】
                - 严格忠实原著剧情脉络、叙事节奏与人物性格，严禁魔改剧情或杜撰原著不存在的反转；
                - 忠实保留原著引号内的真实人物对白（dialogue）与叙事描写/心理活动（narration），无对话的镜头将 dialogue 置为空字符串 ""；
                - 自动从原著中提取真实角色库（characters）与场景库（scenes），每个分镜准确绑定 characterName 与 sceneName。
                """.trimIndent()
            } else {
                """
                【长篇漫画脚本扩写模式】
                - 依据核心梗概自然展开叙事，补全立体的角色设定（characters）与 场景环境（scenes），每个分镜准确绑定 characterName 与 sceneName。
                """.trimIndent()
            }

            val systemPrompt = """
                你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
                核心创作准则：
                1. 严格忠实原著文本、时代背景、人物关系与自然叙事节奏，严禁套用微短剧套路或杜撰夸张反转；
                2. 每个分镜清晰区分画面描述（visualPrompt）、原著旁白（narration）与原著人物对白（dialogue），无对白镜头留空 dialogue；
                3. hookEnding 仅客观记录本章自然的章末余韵或留白（无则留空字符串 ""）。
                $PANEL_RULES
                $adaptationRuleBlock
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
                      "hookEnding": "自然章末余韵（无则留空）",
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "characterName": "角色名",
                          "sceneName": "对应 scenes 中的场景名",
                          "visualPrompt": "${aspect.displayName}漫画单格画面描述（含光影、构图、人物动作）",
                          "narration": "忠实原著的旁白（无则留空）",
                          "dialogue": "原著人物真实对白（无则留空）",
                          "emotionMood": "原著氛围情绪标签"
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
            val premiseSection = if (isNovelAdaptationMode) {
                "原著小说章节正文（请严格忠实原著拆解，完整保留原著核心叙事与真实对白）：\n$premise"
            } else {
                "核心故事梗概：$premise"
            }
            val safeEpisodeCount = episodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)
            val safeShotsPerEpisode = shotsPerEpisode.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
            val userPrompt = """
                作品名：《$title》
                题材：${genre.label}
                画幅：${aspect.displayName}
                视觉风格：${visualStyle.ifBlank { "沿用原著设定" }}
                $premiseSection
                已有角色参考：$charSummary
                ${memoryBlock}请提取角色库与场景库，并生成 $safeEpisodeCount 章，每章约 $safeShotsPerEpisode 个连续漫画分镜（每个镜头务必填写 sceneName、characterName、narration 与 dialogue）。
            """.trimIndent()

            val body = scriptRequestBody(llmConfig) {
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

            val (bundle, wasTruncated) = storyboardResponse(projectId, budgetGate, llmConfig, endpoint, body, "编剧脚本生成")
            val validEpisodes = bundle.episodes.filter { it.shots.isNotEmpty() }
            val truncationSuffix = if (wasTruncated) "（注意：LLM输出曾触发截断并已自动修复，建议核对尾部镜头完整性）" else ""
            mapBundleToDomain(
                projectId = projectId,
                existingCharacters = characters,
                defaultProviderId = defaultProviderId,
                bundle = bundle.copy(episodes = validEpisodes),
                usedRemote = true,
                note = "已通过 ${llmConfig.modelName} 生成 ${validEpisodes.size} 集 AI 分镜$truncationSuffix"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) throw err
            buildStructuredOfflineScript(
                projectId = projectId,
                title = title,
                genre = genre,
                premise = premise,
                characters = characters,
                episodeCount = episodeCount,
                shotsPerEpisode = shotsPerEpisode,
                defaultProviderId = defaultProviderId,
                note = "远程LLM调用回退(${safeFailure(err, llmConfig.apiKey)})，已切换原著忠实本地分镜引擎生成分镜",
                aspectRatio = aspect.ratio,
                visualStyle = visualStyle
            )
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
        targetShotCount: Int = 0
    ): GeneratedScriptResult {
        val nextEpisodeNumber = (previousEpisodes.maxOfOrNull { it.episodeNumber } ?: 0).coerceAtLeast(0) + 1
        val sortedPrev = previousEpisodes.sortedBy { it.episodeNumber }
        val latestEpisode = sortedPrev.lastOrNull()
        val latestMemorySummary = sortedPrev
            .mapNotNull { it.storyMemorySummary.trim().takeIf(String::isNotBlank) }
            .lastOrNull()
            .orEmpty()
        val trimmedSourceNovel = sourceNovelText.trim()
        val resolvedShotCount = when {
            targetShotCount > 0 -> targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
            trimmedSourceNovel.isNotEmpty() -> computeDynamicShotCount(trimmedSourceNovel.length)
            else -> 4
        }

        if (trimmedSourceNovel.length > LONG_CHAPTER_CHUNK_THRESHOLD || trimmedSourceNovel.length > MAX_REMOTE_NOVEL_CHARS) {
            return adaptNovelChapterFaithfully(
                config = config,
                project = project,
                chapterNumber = nextEpisodeNumber,
                chapterTitle = "第${nextEpisodeNumber}章",
                chapterText = trimmedSourceNovel,
                existingCharacters = characters,
                existingScenes = scenes,
                previousChapterSummary = latestMemorySummary,
                targetShotCount = resolvedShotCount,
                budgetGate = budgetGate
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

        return try {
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

            val sourceNovelSection = if (trimmedSourceNovel.isNotEmpty()) {
                """
                本章原著小说正文（请严格忠实原文逐段拆解，完整保留原著叙事与真实人物对白，禁止杜撰原文不存在的反转）：
                $trimmedSourceNovel
                """.trimIndent()
            } else {
                ""
            }

            val systemPrompt = """
                你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
                当前任务：在已有跨章上下文基础上，自然承接上一章的剧情进展、人物状态与末镜画面，创作第 $nextEpisodeNumber 章的漫画分镜脚本，并输出更新后的客观剧情记忆总结（storyMemorySummary）。
                核心要求：
                1. 严格保持前后章节的时空、人物外貌、当前 outfitState 造型与伏笔连续性，优先复用已有角色与场景名称；
                2. 若提供了本章原著小说正文，必须严格忠实原文逐段拆解，完整保留原著旁白（narration）与真实对白（dialogue），严禁加入微短剧套话或强行反转；
                3. hookEnding 仅客观记录本章自然的章末余韵或留白（无则留空字符串 ""），storyMemorySummary 汇总截至第 $nextEpisodeNumber 章的最新剧情进展、人物状态变化与未解伏笔。
                $PANEL_RULES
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
                      "hookEnding": "自然章末余韵（无则留空）",
                      "storyMemorySummary": "本章更新后的客观剧情记忆总结",
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "characterName": "角色名",
                          "sceneName": "场景名",
                          "visualPrompt": "${aspect.displayName}漫画单格画面描述",
                          "narration": "忠实原著的旁白（无则留空）",
                          "dialogue": "原著人物真实对白（无则留空）",
                          "emotionMood": "原著氛围情绪"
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
                $sourceNovelSection
                请严格承接上章剧情脉络与视觉连续性，输出第 $nextEpisodeNumber 章约 $resolvedShotCount 个漫画分镜与更新后的 storyMemorySummary。
            """.trimIndent()

            val body = scriptRequestBody(config) {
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

            val (bundle, wasTruncated) = storyboardResponse(project.id, budgetGate, config, endpoint, body, "连载续写")
            val targetEpItem = bundle.episodes.first { it.shots.isNotEmpty() }

            val updatedMemory = bundle.storyMemorySummary.trim()
                .ifBlank { targetEpItem.storyMemorySummary.trim() }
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

            val truncationSuffix = if (wasTruncated) "（注意：LLM输出曾触发截断并已自动修复）" else ""
            val mapped = mapBundleToDomain(
                projectId = project.id,
                existingCharacters = characters,
                existingScenes = scenes,
                defaultProviderId = project.defaultProviderId,
                bundle = normalizedBundle,
                usedRemote = true,
                note = "已通过 ${config.modelName} 续写第${nextEpisodeNumber}集 AI 分镜$truncationSuffix"
            )
            val mappedEpisode = mapped.episodes.first().copy(
                episodeNumber = nextEpisodeNumber,
                storyMemorySummary = updatedMemory,
                sourceNovelText = trimmedSourceNovel.ifBlank { mapped.episodes.first().sourceNovelText }
            )
            GeneratedScriptResult(
                episode = mappedEpisode,
                shots = mapped.shots.map { it.copy(episodeId = mappedEpisode.id) },
                storyMemorySummary = updatedMemory,
                usedRemoteLlm = true,
                note = mapped.note,
                characters = mapped.characters,
                scenes = mapped.scenes
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) throw err
            buildOfflineEpisodeContinuation(
                project = project,
                nextEpisodeNumber = nextEpisodeNumber,
                latestEpisode = latestEpisode,
                previousMemorySummary = latestMemorySummary,
                characters = characters,
                scenes = scenes,
                previousLastShot = previousLastShot,
                sourceNovelText = trimmedSourceNovel,
                targetShotCount = resolvedShotCount,
                note = "远程LLM续写回退(${safeFailure(err, config.apiKey)})，已切换原著连载本地引擎生成第${nextEpisodeNumber}章"
            )
        }
    }

    suspend fun splitNovelIntoEpisodes(
        config: LlmModelConfig,
        project: DramaProject,
        novelText: String,
        targetEpisodeCount: Int = 3,
        characters: List<CharacterAsset> = emptyList(),
        scenes: List<SceneAsset> = emptyList(),
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): List<GeneratedScriptResult> {
        val trimmedNovel = novelText.trim()
        if (trimmedNovel.isEmpty()) {
            throw IllegalArgumentException("请输入需要拆解的小说或剧本正文")
        }
        val count = targetEpisodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildOfflineSplitEpisodes(
                project = project,
                novelText = trimmedNovel,
                count = count,
                characters = characters,
                scenes = scenes,
                note = "未配置编剧大模型 Key，已使用原著忠实本地拆章引擎拆分为 $count 章"
            )
        }

        // For long novels exceeding single-request limit, split chronologically and adapt each chapter via
        // adaptNovelChapterFaithfully (which chunks automatically) so zero middle text is ever dropped.
        if (trimmedNovel.length > MAX_REMOTE_NOVEL_CHARS) return checkpoints.resume(
            "novel", project.id, config.baseUrl, config.modelName, config.temperature.toString(), count.toString(), trimmedNovel
        ) {
            val segments = segmentNovelText(trimmedNovel, count)
            val results = mutableListOf<GeneratedScriptResult>()
            var accumulatedCharacters = characters
            var accumulatedScenes = scenes
            var runningMemory = ""
            segments.forEachIndexed { idx, segment ->
                val epNum = idx + 1
                val adapted = adaptNovelChapterFaithfully(
                    config = config,
                    project = project,
                    chapterNumber = epNum,
                    chapterTitle = extractFaithfulSegmentTitle(segment, epNum),
                    chapterText = segment,
                    existingCharacters = accumulatedCharacters,
                    existingScenes = accumulatedScenes,
                    previousChapterSummary = runningMemory,
                    targetShotCount = 0,
                    budgetGate = budgetGate
                )
                val newChars = adapted.characters.filter { ch ->
                    accumulatedCharacters.none { it.id == ch.id }
                }
                val newScenes = adapted.scenes.filter { sc ->
                    accumulatedScenes.none { it.id == sc.id }
                }
                accumulatedCharacters = accumulatedCharacters + newChars
                accumulatedScenes = accumulatedScenes + newScenes
                runningMemory = adapted.storyMemorySummary.ifBlank { runningMemory }
                results.add(
                    adapted.copy(
                        episode = adapted.episode.copy(
                            episodeNumber = epNum,
                            sourceNovelText = segment
                        ),
                        characters = newChars,
                        scenes = newScenes
                    )
                )
            }
            results
        }

        return try {
            val endpoint = scriptEndpoint(config)
            val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)

            val characterContext = if (characters.isEmpty()) {
                "暂无预设角色，请严格从原文提取真实出场人物，严禁杜撰不存在的角色"
            } else {
                characters.joinToString("\n") { char ->
                    "- ${char.name}（${char.roleTag}）：外貌=${char.appearancePrompt}；服装=${char.wardrobePrompt}"
                }
            }

            val sceneContext = if (scenes.isEmpty()) {
                "暂无预设场景，请从原文自动提炼真实核心场景"
            } else {
                scenes.joinToString("\n") { scene ->
                    "- ${scene.name}：${scene.environmentPrompt}（光影：${scene.lightingStyle}）"
                }
            }

            val systemPrompt = """
                你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
                当前任务：将用户提供的小说正文按原著自然叙事结构与时间顺序，忠实拆解为 $count 章连续漫画分镜脚本。
                核心拆解原则：
                1. 严格忠实原著剧情、人物性格、时代质感与叙事顺序，严禁魔改剧情、严禁删减中段情节、严禁加入微短剧套话或强行反转；
                2. 每章提炼客观剧情梗概（episodeSynopsis）、契合原著的章节标题（episodeTitle），hookEnding 仅记录本章自然的章末余韵或留白（无则留空字符串 ""）；
                3. 每章生成契合篇幅的 ${aspect.ratio} 漫画分镜，清晰区分旁白（narration）与原著真实人物对白（dialogue），无对白镜头留空 dialogue；
                4. 为每章提取或复用原著真实角色（characters）与场景（scenes），确保每个分镜绑定准确的 characterName 与 sceneName。
                $PANEL_RULES
                必须严格只返回纯 JSON，格式如下：
                {
                  "episodes": [
                    {
                      "episodeNumber": 1,
                      "episodeTitle": "第1章：...",
                      "episodeSynopsis": "本章客观剧情梗概",
                      "hookEnding": "自然章末余韵（无则留空）",
                      "characters": [
                        {
                          "name": "角色名",
                          "roleTag": "主角|配角|关键人物",
                          "appearancePrompt": "符合原著描写的外貌气质锚点",
                          "wardrobePrompt": "符合时代背景与原著描写的服装造型"
                        }
                      ],
                      "scenes": [
                        {
                          "name": "场景名",
                          "environmentPrompt": "${aspect.ratio}场景空间与美术陈设细节",
                          "lightingStyle": "场景光影氛围"
                        }
                      ],
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "characterName": "角色名",
                          "sceneName": "场景名",
                          "visualPrompt": "${aspect.displayName}漫画单格画面描述",
                          "narration": "忠实原著的旁白（无则留空）",
                          "dialogue": "原著人物真实对白（无则留空）",
                          "emotionMood": "原著氛围情绪"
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
                作品简介：${project.logline}
                目标拆解章数：$count 章
                已有角色参考：
                $characterContext
                已有场景参考：
                $sceneContext
                原著小说正文（共 ${trimmedNovel.length} 字，请严格忠实原著按顺序拆解为 $count 章，不得遗漏原著关键叙事与对白）：
                $trimmedNovel
            """.trimIndent()

            val body = scriptRequestBody(config) {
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

            val response = storyboardResponse(project.id, budgetGate, config, endpoint, body, "长文本智能拆集", splitNovel = true)
            val splitBundle = checkNotNull(response.split)
            val wasTruncated = response.truncated
            val validEpisodes = splitBundle.episodes.filter { it.shots.isNotEmpty() }

            val targetEpisodes = validEpisodes.take(count)
            val sourceSegments = segmentNovelText(trimmedNovel, targetEpisodes.size)
            val results = mutableListOf<GeneratedScriptResult>()
            var accumulatedCharacters = characters
            var accumulatedScenes = scenes
            var runningMemory = splitBundle.storyMemorySummary.trim()
            val truncationSuffix = if (wasTruncated) "（注意：LLM输出曾触发截断并已自动修复）" else ""

            targetEpisodes.forEachIndexed { idx, epItem ->
                val epNum = if (epItem.episodeNumber > 0) epItem.episodeNumber else idx + 1
                val segmentText = sourceSegments.getOrElse(idx) { trimmedNovel }
                val epTitle = epItem.episodeTitle.trim()
                    .ifBlank { epItem.title.trim() }
                    .ifBlank { extractFaithfulSegmentTitle(segmentText, epNum) }
                val epSynopsis = epItem.episodeSynopsis.trim()
                    .ifBlank { epItem.synopsis.trim() }
                    .ifBlank { buildObjectiveChapterSynopsis(segmentText) }
                val epHook = epItem.hookEnding.trim()

                runningMemory = epItem.storyMemorySummary.trim().ifBlank {
                    buildUpdatedMemorySummary(
                        previousMemory = runningMemory,
                        episodeNumber = epNum,
                        title = epTitle,
                        synopsis = epSynopsis,
                        hookEnding = epHook
                    )
                }

                val singleBundle = GeneratedStoryboardBundle(
                    characters = if (idx == 0) (splitBundle.characters + epItem.characters) else epItem.characters,
                    scenes = if (idx == 0) (splitBundle.scenes + epItem.scenes) else epItem.scenes,
                    episodes = listOf(
                        GeneratedEpisodeItem(
                            episodeNumber = epNum,
                            title = epTitle,
                            synopsis = epSynopsis,
                            hookEnding = epHook,
                            storyMemorySummary = runningMemory,
                            shots = epItem.shots
                        )
                    ),
                    storyMemorySummary = runningMemory
                )

                val mapped = mapBundleToDomain(
                    projectId = project.id,
                    existingCharacters = accumulatedCharacters,
                    existingScenes = accumulatedScenes,
                    defaultProviderId = project.defaultProviderId,
                    bundle = singleBundle,
                    usedRemote = true,
                    note = "已通过 ${config.modelName} 原著忠实拆解为 ${targetEpisodes.size} 章（第${epNum}章）$truncationSuffix"
                )
                val newChars = mapped.characters.filter { char ->
                    accumulatedCharacters.none { it.id == char.id }
                }
                val newScenes = mapped.scenes.filter { scene ->
                    accumulatedScenes.none { it.id == scene.id }
                }
                accumulatedCharacters = accumulatedCharacters + newChars
                accumulatedScenes = accumulatedScenes + newScenes

                val mappedEpisode = mapped.episodes.first().copy(
                    episodeNumber = epNum,
                    storyMemorySummary = runningMemory,
                    sourceNovelText = segmentText
                )
                results.add(
                    GeneratedScriptResult(
                        episode = mappedEpisode,
                        shots = mapped.shots.map { it.copy(episodeId = mappedEpisode.id) },
                        storyMemorySummary = runningMemory,
                        usedRemoteLlm = true,
                        note = mapped.note,
                        characters = newChars,
                        scenes = newScenes
                    )
                )
            }
            results
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) throw err
            buildOfflineSplitEpisodes(
                project = project,
                novelText = trimmedNovel,
                count = count,
                characters = characters,
                scenes = scenes,
                note = "远程LLM拆集回退(${safeFailure(err, config.apiKey)})，已切换原著忠实本地拆章引擎"
            )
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
        continuityDirectiveBlock: String = ""
    ): GeneratedScriptBundle {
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
            if (config.apiKey.isBlank() || config.baseUrl.isBlank()) return work()
            return checkpoints.resume(
                "chapter", project.id, config.baseUrl, config.modelName, config.temperature.toString(),
                safeChapterNumber.toString(), resolvedTitle, safeShotCount.toString(),
                previousChapterSummary, arcContextBlock, continuityDirectiveBlock, project.storyBibleNotes,
                trimmedChapter, work = work
            )
        }

        if (trimmedChapter.length > LONG_CHAPTER_CHUNK_THRESHOLD || trimmedChapter.length > MAX_REMOTE_NOVEL_CHARS) {
            val chunks = splitLongChapterIntoChunks(trimmedChapter, DEFAULT_LONG_CHAPTER_CHUNK_CHARS)
            if (chunks.size > 1) {
                return withCheckpoint {
                    adaptLongChapterInChunks(
                        config = config,
                        project = project,
                        chapterNumber = safeChapterNumber,
                        chapterTitle = resolvedTitle,
                        fullChapterText = trimmedChapter,
                        chunks = chunks,
                        existingCharacters = existingCharacters,
                        existingScenes = existingScenes,
                        previousChapterSummary = previousChapterSummary,
                        arcContextBlock = arcContextBlock,
                        continuityDirectiveBlock = continuityDirectiveBlock,
                        targetShotCount = safeShotCount,
                        budgetGate = budgetGate
                    )
                }
            }
        }

        val combinedSingleChunkContext = buildPinnedAndRollingContext(
            pinnedDirectives = combinePinnedDirectives(arcContextBlock, continuityDirectiveBlock),
            rollingMemory = previousChapterSummary,
            tailSummary = ""
        )

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = trimmedChapter,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = combinedSingleChunkContext,
                targetShotCount = safeShotCount,
                note = "未配置编剧大模型 Key，已使用原著忠实本地拆解引擎生成第${safeChapterNumber}章分镜"
            )
        }

        return try {
            withCheckpoint {
                adaptSingleChapterChunkRemote(
                    config = config,
                    project = project,
                    chapterNumber = safeChapterNumber,
                    chapterTitle = resolvedTitle,
                    chapterText = trimmedChapter,
                    existingCharacters = existingCharacters,
                    existingScenes = existingScenes,
                    previousChapterSummary = combinedSingleChunkContext,
                    targetShotCount = safeShotCount.coerceAtMost(MAX_SHOTS_PER_CHUNK),
                    budgetGate = budgetGate
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) throw err
            buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = trimmedChapter,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = combinedSingleChunkContext,
                targetShotCount = safeShotCount,
                note = "远程LLM原著改编回退(${safeFailure(err, config.apiKey)})，已切换原著忠实本地拆解引擎"
            )
        }
    }

    fun splitLongChapterIntoChunks(
        text: String,
        maxChunkChars: Int = DEFAULT_LONG_CHAPTER_CHUNK_CHARS
    ): List<String> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return emptyList()
        val limit = maxChunkChars.coerceAtLeast(100)
        if (trimmed.length <= limit) return listOf(trimmed)

        val paragraphs = trimmed.split(Regex("\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (paragraphs.isEmpty()) return listOf(trimmed)

        val chunks = mutableListOf<String>()
        val current = StringBuilder()

        fun flushCurrent() {
            if (current.isNotEmpty()) {
                chunks.add(current.toString())
                current.setLength(0)
            }
        }

        fun splitOversizedParagraph(paragraph: String): List<String> {
            if (paragraph.length <= limit) return listOf(paragraph)
            val pieces = mutableListOf<String>()
            val sentences = Regex("[^。！？；.!?\n]+[。！？；.!?\n]?")
                .findAll(paragraph)
                .map { it.value }
                .filter { it.isNotEmpty() }
                .toList()
            val sentenceBuf = StringBuilder()

            fun flushSentenceBuf() {
                if (sentenceBuf.isNotEmpty()) {
                    pieces.add(sentenceBuf.toString())
                    sentenceBuf.setLength(0)
                }
            }

            for (sentence in sentences) {
                if (sentence.length > limit) {
                    flushSentenceBuf()
                    var start = 0
                    while (start < sentence.length) {
                        var end = (start + limit).coerceAtMost(sentence.length)
                        if (end < sentence.length && Character.isLowSurrogate(sentence[end])) {
                            end = (end - 1).coerceAtLeast(start + 1)
                        }
                        pieces.add(sentence.substring(start, end))
                        start = end
                    }
                } else {
                    if (sentenceBuf.isNotEmpty() && sentenceBuf.length + sentence.length > limit) {
                        flushSentenceBuf()
                    }
                    sentenceBuf.append(sentence)
                }
            }
            flushSentenceBuf()
            return pieces
        }

        for (paragraph in paragraphs) {
            if (paragraph.length > limit) {
                flushCurrent()
                chunks.addAll(splitOversizedParagraph(paragraph))
            } else {
                val sepLen = if (current.isEmpty()) 0 else 1
                if (current.isNotEmpty() && current.length + sepLen + paragraph.length > limit) {
                    flushCurrent()
                }
                if (current.isNotEmpty()) {
                    current.append('\n')
                }
                current.append(paragraph)
            }
        }
        flushCurrent()
        return chunks
    }

    private suspend fun adaptLongChapterInChunks(
        config: LlmModelConfig,
        project: DramaProject,
        chapterNumber: Int,
        chapterTitle: String,
        fullChapterText: String,
        chunks: List<String>,
        existingCharacters: List<CharacterAsset>,
        existingScenes: List<SceneAsset>,
        previousChapterSummary: String,
        arcContextBlock: String = "",
        continuityDirectiveBlock: String = "",
        targetShotCount: Int,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): GeneratedScriptBundle {
        val totalChunkChars = chunks.sumOf { it.length }.coerceAtLeast(1)
        val hasRemoteConfig = config.apiKey.isNotBlank() && config.baseUrl.isNotBlank()

        val mergedShots = mutableListOf<StoryboardShot>()
        val accumulatedCharacters = existingCharacters.toMutableList()
        val accumulatedScenes = existingScenes.toMutableList()
        val newlyDiscoveredCharacters = mutableListOf<CharacterAsset>()
        val newlyDiscoveredScenes = mutableListOf<SceneAsset>()

        var anyRemoteUsed = false
        var fallbackCount = 0
        var lastTailSummary = ""
        val (extractedPinned, pureRollingSummary) = splitPinnedDirectivesFromSummary(previousChapterSummary)
        val pinnedDirectives = combinePinnedDirectives(
            arcContextBlock,
            continuityDirectiveBlock,
            extractedPinned
        )
        var runningChunkMemory = pureRollingSummary.takeLast(MAX_STORY_MEMORY_CHARS)
        val llmChunkMemories = mutableListOf<String>()
        val resolvedTitle = chapterTitle
        var resolvedHookEnding = ""
        val chunkSynopses = mutableListOf<String>()

        chunks.forEachIndexed { idx, chunkText ->
            val perChunkShotCount = round(
                targetShotCount.toDouble() * (chunkText.length.toDouble() / totalChunkChars.toDouble())
            ).toInt().coerceIn(4, MAX_SHOTS_PER_CHUNK)

            val tailSummaryWithHeader = if (lastTailSummary.isNotBlank()) {
                "【上段末句承接摘要（第${idx}/${chunks.size}段）】$lastTailSummary"
            } else {
                ""
            }
            val chunkContext = buildPinnedAndRollingContext(
                pinnedDirectives = pinnedDirectives,
                rollingMemory = runningChunkMemory.takeLast(MAX_STORY_MEMORY_CHARS),
                tailSummary = tailSummaryWithHeader
            )

            val chunkBundle = if (!hasRemoteConfig) {
                buildFaithfulOfflineChapterBundle(
                    project = project,
                    chapterNumber = chapterNumber,
                    chapterTitle = chapterTitle,
                    chapterText = chunkText,
                    existingCharacters = accumulatedCharacters,
                    existingScenes = accumulatedScenes,
                    previousChapterSummary = chunkContext,
                    targetShotCount = perChunkShotCount,
                    note = "未配置编剧大模型 Key，已使用原著忠实本地分段拆解引擎（第${idx + 1}/${chunks.size}段）"
                )
            } else {
                try {
                    val remoteResult = adaptSingleChapterChunkRemote(
                        config = config,
                        project = project,
                        chapterNumber = chapterNumber,
                        chapterTitle = "$chapterTitle（第${idx + 1}/${chunks.size}段）",
                        chapterText = chunkText,
                        existingCharacters = accumulatedCharacters,
                        existingScenes = accumulatedScenes,
                        previousChapterSummary = chunkContext,
                        targetShotCount = perChunkShotCount,
                        budgetGate = budgetGate
                    )
                    anyRemoteUsed = true
                    remoteResult
                } catch (ce: CancellationException) {
                    throw ce
                } catch (be: BudgetExceededException) {
                    throw be
                } catch (err: Exception) {
                    if (err.isFatalProviderAuthFailure()) throw err
                    fallbackCount++
                    buildFaithfulOfflineChapterBundle(
                        project = project,
                        chapterNumber = chapterNumber,
                        chapterTitle = chapterTitle,
                        chapterText = chunkText,
                        existingCharacters = accumulatedCharacters,
                        existingScenes = accumulatedScenes,
                        previousChapterSummary = chunkContext,
                        targetShotCount = perChunkShotCount,
                        note = "第${idx + 1}/${chunks.size}段远程回退(${safeFailure(err, config.apiKey, 40)})，已切换本地分段拆解"
                    )
                }
            }

            chunkBundle.characters.forEach { ch ->
                val existingIndex = CharacterNameMatcher.buildUniqueNameIndex(accumulatedCharacters)
                val chKey = normalizeAssetKeyForMatch(ch.name)
                val chAliases = ch.aliases.map { normalizeAssetKeyForMatch(it) }.filter { it.isNotEmpty() }
                val exists = accumulatedCharacters.any { it.id == ch.id } ||
                    (chKey.isNotEmpty() && (
                        chKey in existingIndex ||
                            accumulatedCharacters.any { normalizeAssetKeyForMatch(it.name) == chKey }
                        )) ||
                    chAliases.any { it in existingIndex }
                if (!exists) {
                    accumulatedCharacters.add(ch)
                    newlyDiscoveredCharacters.add(ch)
                }
            }
            chunkBundle.scenes.forEach { sc ->
                val scKey = normalizeAssetKeyForMatch(sc.name)
                val exists = accumulatedScenes.any {
                    it.id == sc.id || (scKey.isNotEmpty() && normalizeAssetKeyForMatch(it.name) == scKey)
                }
                if (!exists) {
                    accumulatedScenes.add(sc)
                    newlyDiscoveredScenes.add(sc)
                }
            }

            mergedShots.addAll(chunkBundle.shots)
            val chunkSynopsis = chunkBundle.episode.synopsis.trim()
            if (chunkSynopsis.isNotBlank()) {
                chunkSynopses.add(chunkSynopsis)
            }
            val chunkMemory = chunkBundle.storyMemorySummary.trim()
                .ifBlank { chunkBundle.episode.storyMemorySummary.trim() }
            if (chunkMemory.isNotBlank()) {
                if (chunkBundle.usedRemoteLlm) {
                    llmChunkMemories.add(chunkMemory)
                }
                runningChunkMemory = mergeMemoryWindow(runningChunkMemory, chunkMemory, MAX_STORY_MEMORY_CHARS)
            }
            if (idx == chunks.lastIndex && chunkBundle.episode.hookEnding.isNotBlank()) {
                resolvedHookEnding = chunkBundle.episode.hookEnding.trim()
            }
            lastTailSummary = buildChunkTailSummary(chunkText, chunkBundle.shots)
        }

        val mergedEpisodeId = "ep_${UUID.randomUUID().toString().take(8)}"
        val renumberedShots = mergedShots.mapIndexed { index, shot ->
            shot.copy(
                episodeId = mergedEpisodeId,
                shotIndex = index + 1
            )
        }

        val mergedSynopsis = chunkSynopses
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .ifBlank { buildObjectiveChapterSynopsis(fullChapterText) }
        val updatedMemory = if (llmChunkMemories.isNotEmpty()) {
            runningChunkMemory.ifBlank {
                llmChunkMemories.joinToString("\n").takeLast(MAX_STORY_MEMORY_CHARS)
            }
        } else {
            buildFaithfulMemorySummary(
                previousSummary = previousChapterSummary,
                chapterNumber = chapterNumber,
                chapterTitle = resolvedTitle,
                synopsis = mergedSynopsis
            )
        }

        val mergedEpisode = Episode(
            id = mergedEpisodeId,
            projectId = project.id,
            episodeNumber = chapterNumber,
            title = resolvedTitle,
            synopsis = mergedSynopsis,
            hookEnding = resolvedHookEnding,
            storyMemorySummary = updatedMemory,
            sourceNovelText = fullChapterText
        )

        val mergedNote = when {
            !hasRemoteConfig -> "未配置编剧大模型 Key，已将超长第${chapterNumber}章自动切分为${chunks.size}段并合并为${renumberedShots.size}镜"
            anyRemoteUsed && fallbackCount == 0 -> "已通过 ${config.modelName} 将超长第${chapterNumber}章自动分段（${chunks.size}段）顺序拆镜并合并（共${renumberedShots.size}镜）"
            anyRemoteUsed -> "已将超长第${chapterNumber}章分段拆镜合并（${chunks.size}段，其中${fallbackCount}段本地兜底，共${renumberedShots.size}镜）"
            else -> "远程LLM分段调用回退，已使用本地原著忠实分段拆解引擎完整保留全部${chunks.size}段（共${renumberedShots.size}镜）"
        }

        return GeneratedScriptBundle(
            episode = mergedEpisode,
            shots = renumberedShots,
            storyMemorySummary = updatedMemory,
            usedRemoteLlm = anyRemoteUsed,
            note = mergedNote,
            characters = newlyDiscoveredCharacters,
            scenes = newlyDiscoveredScenes
        )
    }

    private fun buildChunkTailSummary(chunkText: String, chunkShots: List<StoryboardShot>): String {
        val compactSource = chunkText.replace(Regex("\\s+"), " ").trim()
        val tailText = if (compactSource.length > MAX_CHUNK_HANDOFF_TAIL_CHARS) {
            "…${compactSource.takeLast(MAX_CHUNK_HANDOFF_TAIL_CHARS)}"
        } else {
            compactSource
        }
        val lastShot = chunkShots.lastOrNull()
        val lastShotHint = buildList {
            lastShot?.visualPrompt?.trim()?.take(80)?.takeIf { it.isNotEmpty() }?.let { add("画面：$it") }
            lastShot?.dialogue?.trim()?.take(60)?.takeIf { it.isNotEmpty() }?.let { add("对白：$it") }
            lastShot?.narration?.trim()?.take(60)?.takeIf { it.isNotEmpty() }?.let { add("旁白：$it") }
        }.joinToString("；")
        return if (lastShotHint.isNotBlank()) {
            "上段末段原文：$tailText；上段末镜（$lastShotHint）"
        } else {
            "上段末段原文：$tailText"
        }
    }

    /** Single-request scripts need the same Room commit boundary as multi-chunk adaptations. */
    private suspend fun storyboardResponse(
        projectId: String,
        budgetGate: (suspend (Double, String) -> Unit)?,
        config: LlmModelConfig,
        endpoint: String,
        body: String,
        action: String,
        splitNovel: Boolean = false
    ): ChapterResponse {
        val digest = body.encodeUtf8().sha256().hex()
        suspend fun request(): ChapterResponse {
            val checkpoint = currentCoroutineContext()[ChapterCheckpoint]
            val cached = checkpoint?.let { synchronized(it.responses) { it.responses[digest] } }
            if (cached != null) {
                val valid = if (splitNovel) cached.split?.episodes?.any { it.shots.isNotEmpty() } == true
                    else cached.bundle.episodes.any { it.shots.isNotEmpty() }
                if (!valid) throw BudgetExceededException("改编断点内容异常，已阻止重复付费请求")
                return cached
            }
            val resp = postScriptRequest(budgetGate, config, endpoint, body, action)
            if (!resp.isSuccessful) throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            val json = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "LLM ${action}返回非 JSON 对象响应", resp.body)
            val protocol = scriptProtocolFor(config)
            val content = extractScriptResponseText(json, protocol)
            if (content.isBlank()) throw AdapterException(resp.code, "LLM ${action}返回空文本内容", resp.body)
            val extracted = extractJsonPayloadWithStatus(content)
            val truncated = extracted.wasTruncatedRepaired ||
                extractScriptFinishReason(json, protocol).equals("length", ignoreCase = true)
            if (truncated) logger.warning("$action: LLM JSON output was truncated")
            val response = if (splitNovel) {
                val split = parseSplitNovelBundle(extracted.json, alreadyExtracted = true)
                if (split.episodes.none { it.shots.isNotEmpty() }) throw AdapterException(resp.code, "LLM 返回空拆集结果", resp.body)
                ChapterResponse(GeneratedStoryboardBundle(), truncated, split)
            } else {
                val bundle = lenientJson.decodeFromString<GeneratedStoryboardBundle>(extracted.json)
                if (bundle.episodes.none { it.shots.isNotEmpty() }) throw AdapterException(resp.code, "LLM 返回空分镜列表", resp.body)
                ChapterResponse(bundle, truncated)
            }
            checkpoint?.record(digest, response)
            return response
        }
        // Nested requests share the enclosing chapter's rolling-memory checkpoint. Standalone
        // generator calls with no final database writer should not leave a new draft behind.
        val context = currentCoroutineContext()
        if (context[ChapterCheckpoint] != null || context[ScriptCheckpointCommit] == null) return request()
        return checkpoints.resume("script", projectId, action, endpoint, digest) { request() }
    }

    private suspend fun adaptSingleChapterChunkRemote(
        config: LlmModelConfig,
        project: DramaProject,
        chapterNumber: Int,
        chapterTitle: String,
        chapterText: String,
        existingCharacters: List<CharacterAsset>,
        existingScenes: List<SceneAsset>,
        previousChapterSummary: String,
        targetShotCount: Int,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        maxTailContinuationRounds: Int = MAX_TAIL_CONTINUATION_ROUNDS
    ): GeneratedScriptBundle {
        val endpoint = scriptEndpoint(config)

        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)
        val characterContext = if (existingCharacters.isEmpty()) {
            "暂无已有角色，请严格依据原著正文提取本章出场的真实人物，严禁杜撰不存在的角色"
        } else {
            existingCharacters.joinToString("\n") { char ->
                val outfit = char.outfitState.trim().ifBlank { char.wardrobePrompt.trim() }
                val aliasText = char.aliases.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "；别名：$it" }.orEmpty()
                "- ${char.name}（${char.roleTag}$aliasText）：外貌=${char.appearancePrompt}；服装/造型=${outfit}"
            }
        }

        val sceneContext = if (existingScenes.isEmpty()) {
            "暂无已有场景，请严格依据原著正文提取本章出现的真实环境与地点"
        } else {
            existingScenes.joinToString("\n") { scene ->
                "- ${scene.name}：${scene.environmentPrompt}（光影：${scene.lightingStyle}）"
            }
        }

        val storyBibleBlock = project.storyBibleNotes.trim()
            .ifBlank { "无额外设定说明，请完全忠实于原著章节正文" }
        val previousSummaryBlock = previousChapterSummary.trim()
            .ifBlank { "无前章回顾（本章为起始章节或独立章节）" }

        val systemPrompt = """
            你是一位擅长长篇小说改编的漫画编剧与漫画分镜导演。
            当前任务：将用户提供的原著小说章节逐段拆解为约 $targetShotCount 个漫画分镜。
            $PANEL_RULES
            必须严格遵守以下原著忠实改编铁律：
            1. 严格忠实原著剧情、人物性格、时代氛围与叙事节奏，严禁魔改、严禁杜撰原著不存在的剧情反转，严禁加入“爽剧3秒钩子 / 打脸反转 / 霸总套话 / 卡点断章”等微短剧套话；
            2. 逐段拆解原著内容，清晰拆分每个分镜的五要素：
               - narration（原著旁白）：忠实保留原著中的叙事描写、心理活动、环境铺垫与时间过渡；纯对话镜头可留空字符串 ""；
               - dialogue（原著人物对白）：严格保留原著引号内的人物真实台词，无对话的叙事或空镜镜头必须留空字符串 ""；
               - visualPrompt（漫画单格画面）：描写人物动作、神态微表情、环境空间与自然光影，严禁出现低质网剧套话；
               - scale（景别：ECU|CU|MS|WS|OTS）；
               - emotionMood（契合原著语境的真实氛围情绪，如“沉静苍凉”“压抑克制”“温和日常”“凝重对峙”）；
            3. 严格保持全书跨章一致性：遵循世界观设定（Story Bible）、前章剧情脉络、已有角色外貌服装与已有场景，优先复用已有角色名与场景名，仅在原著出现新角色或新地点时补充；
            4. storyMemorySummary 需客观概括截至本章的剧情进展与原著伏笔，hookEnding 仅记录本章自然的章末余韵或留白（无则留空）。
            必须严格只返回纯 JSON，格式如下：
            {
              "storyMemorySummary": "截至第${chapterNumber}章的客观剧情记忆与伏笔记录",
              "characters": [
                {
                  "name": "原著角色名",
                  "roleTag": "主角|配角|关键人物",
                  "appearancePrompt": "符合原著描写的外貌与气质锚点",
                  "wardrobePrompt": "符合时代背景与原著描写的服装造型"
                }
              ],
              "scenes": [
                {
                  "name": "原著场景名",
                  "environmentPrompt": "${aspect.ratio}场景空间与美术陈设细节",
                  "lightingStyle": "场景光影与氛围风格"
                }
              ],
              "episodes": [
                {
                  "episodeNumber": $chapterNumber,
                  "title": "$chapterTitle",
                  "synopsis": "本章忠实剧情梗概",
                  "hookEnding": "本章自然章末余韵（无则留空）",
                  "storyMemorySummary": "更新后的客观章节记忆总结",
                  "shots": [
                    {
                      "scale": "WS|MS|CU|ECU|OTS",
                      "characterName": "出场角色名（纯空镜可留空）",
                      "sceneName": "对应 scenes 中的场景名",
                      "visualPrompt": "漫画单格画面描述（含光影、构图、人物微表情与动作）",
                      "narration": "忠实原著的旁白（叙事/心理/环境描写，无则留空）",
                      "dialogue": "原著人物真实对白（无对话则留空）",
                      "emotionMood": "原著氛围情绪"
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
            视觉风格：${project.visualStyle}
            作品简介：${project.logline}
            世界观与全书设定（Story Bible）：
            $storyBibleBlock
            前章剧情摘要（previousChapterSummary）：
            $previousSummaryBlock
            已有角色档案：
            $characterContext
            已有场景档案：
            $sceneContext
            当前章节：第 $chapterNumber 章《$chapterTitle》
            目标分镜数量：约 $targetShotCount 镜
            原著章节正文：
            $chapterText
        """.trimIndent()

        val body = scriptRequestBody(config) {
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

        // Re-map validated responses to the current asset IDs. The exact request body binds each
        // hit to the rolling story memory, character and scene inputs, prompt and model settings.
        val (bundle, wasTruncated) = storyboardResponse(project.id, budgetGate, config, endpoint, body, "原著章节忠实改编")
        val targetEpItem = bundle.episodes.first { it.shots.isNotEmpty() }

        val resolvedEpTitle = targetEpItem.title.trim().ifBlank { chapterTitle }
        val resolvedSynopsis = targetEpItem.synopsis.trim()
            .ifBlank { buildObjectiveChapterSynopsis(chapterText) }
        val updatedMemory = bundle.storyMemorySummary.trim()
            .ifBlank { targetEpItem.storyMemorySummary.trim() }
            .ifBlank {
                buildFaithfulMemorySummary(
                    previousSummary = previousChapterSummary,
                    chapterNumber = chapterNumber,
                    chapterTitle = resolvedEpTitle,
                    synopsis = resolvedSynopsis
                )
            }

        val normalizedBundle = bundle.copy(
            episodes = listOf(
                targetEpItem.copy(
                    episodeNumber = chapterNumber,
                    title = resolvedEpTitle,
                    synopsis = resolvedSynopsis,
                    storyMemorySummary = updatedMemory
                )
            ),
            storyMemorySummary = updatedMemory
        )

        val mapped = mapBundleToDomain(
            projectId = project.id,
            existingCharacters = existingCharacters,
            existingScenes = existingScenes,
            defaultProviderId = project.defaultProviderId,
            bundle = normalizedBundle,
            usedRemote = true,
            note = "已通过 ${config.modelName} 原著忠实改编第${chapterNumber}章（共${targetEpItem.shots.size}镜）"
        )
        val mappedEpisode = mapped.episodes.first().copy(
            episodeNumber = chapterNumber,
            title = resolvedEpTitle,
            synopsis = resolvedSynopsis,
            storyMemorySummary = updatedMemory,
            sourceNovelText = chapterText
        )
        var finalShots = mapped.shots.map { it.copy(episodeId = mappedEpisode.id) }
        var finalChars = mapped.characters
        var finalScenes = mapped.scenes
        var finalMemory = updatedMemory
        var finalNote = mapped.note

        if (wasTruncated) {
            val (pinnedForRetry, _) = splitPinnedDirectivesFromSummary(previousChapterSummary)
            var completedRetryRounds = 0
            var previousTailLen = Int.MAX_VALUE
            var round = 0
            while (round < maxTailContinuationRounds) {
                val remainingTail = extractUncoveredChapterTail(chapterText, finalShots)
                if (remainingTail.length < 120 || remainingTail.length >= previousTailLen - 40) {
                    break
                }
                previousTailLen = remainingTail.length
                round++

                val remainingShots = (targetShotCount - finalShots.size).coerceIn(2, MAX_SHOTS_PER_CHUNK)
                val coveredPrefixLen = (chapterText.length - remainingTail.length).coerceAtLeast(0)
                val tailHint = buildChunkTailSummary(chapterText.take(coveredPrefixLen), finalShots)
                val retryContext = buildPinnedAndRollingContext(
                    pinnedDirectives = pinnedForRetry,
                    rollingMemory = finalMemory.takeLast(MAX_STORY_MEMORY_CHARS),
                    tailSummary = if (tailHint.isNotBlank()) "【截断续补承接（第${round}轮）】$tailHint" else ""
                )
                val retryBundle = try {
                    adaptSingleChapterChunkRemote(
                        config = config,
                        project = project,
                        chapterNumber = chapterNumber,
                        chapterTitle = "${resolvedEpTitle}（尾段续补${round}）",
                        chapterText = remainingTail,
                        existingCharacters = (existingCharacters + finalChars).distinctBy { it.id },
                        existingScenes = (existingScenes + finalScenes).distinctBy { it.id },
                        previousChapterSummary = retryContext,
                        targetShotCount = remainingShots,
                        budgetGate = budgetGate,
                        maxTailContinuationRounds = 0
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (be: BudgetExceededException) {
                    throw be
                } catch (retryErr: Exception) {
                    if (retryErr.isFatalProviderAuthFailure()) throw retryErr
                    logger.warning("adaptSingleChapterChunkRemote: tail retry round $round failed: ${safeFailure(retryErr, config.apiKey)}")
                    null
                }

                if (retryBundle == null || retryBundle.shots.isEmpty()) {
                    break
                }
                val combinedShots = (finalShots + retryBundle.shots).mapIndexed { index, shot ->
                    shot.copy(episodeId = mappedEpisode.id, shotIndex = index + 1)
                }
                finalShots = combinedShots
                val mergedCharPool = finalChars.toMutableList()
                val extraChars = retryBundle.characters.filter { ch ->
                    val key = normalizeAssetKeyForMatch(ch.name)
                    if (key.isEmpty()) return@filter false
                    val existingIndex = CharacterNameMatcher.buildUniqueNameIndex(mergedCharPool)
                    val aliasKeys = ch.aliases.map { normalizeAssetKeyForMatch(it) }.filter { it.isNotEmpty() }
                    val dup = mergedCharPool.any { it.id == ch.id || normalizeAssetKeyForMatch(it.name) == key } ||
                        key in existingIndex ||
                        aliasKeys.any { it in existingIndex }
                    if (!dup) mergedCharPool.add(ch)
                    !dup
                }
                finalChars = finalChars + extraChars
                val existingSceneKeys = finalScenes.map { normalizeAssetKeyForMatch(it.name) }.toMutableSet()
                val extraScenes = retryBundle.scenes.filter { sc ->
                    val k = normalizeAssetKeyForMatch(sc.name)
                    k.isNotEmpty() && existingSceneKeys.add(k)
                }
                finalScenes = finalScenes + extraScenes
                if (retryBundle.storyMemorySummary.isNotBlank()) {
                    finalMemory = mergeMemoryWindow(finalMemory, retryBundle.storyMemorySummary, MAX_STORY_MEMORY_CHARS)
                }
                completedRetryRounds++
            }

            finalNote = if (completedRetryRounds > 0) {
                "已通过 ${config.modelName} 原著忠实改编第${chapterNumber}章（共${finalShots.size}镜；检测到截断并已自动续补尾段 ${completedRetryRounds} 轮）"
            } else {
                "${mapped.note}（注意：LLM输出曾触发截断并已自动修复，请检查尾段分镜完整性）"
            }
        }

        return GeneratedScriptBundle(
            episode = mappedEpisode.copy(storyMemorySummary = finalMemory),
            shots = finalShots,
            storyMemorySummary = finalMemory,
            usedRemoteLlm = true,
            note = finalNote,
            characters = finalChars,
            scenes = finalScenes
        )
    }

    private fun splitPinnedDirectivesFromSummary(summary: String): Pair<String, String> {
        val trimmed = summary.trim()
        if (trimmed.isEmpty()) return "" to ""
        val pinnedLines = mutableListOf<String>()
        val rollingLines = mutableListOf<String>()
        var inContinuityBlock = false

        for (line in trimmed.lineSequence()) {
            val t = line.trim()
            when {
                t.startsWith("[CONTINUITY LOCK") -> {
                    inContinuityBlock = true
                    pinnedLines.add(line)
                }
                inContinuityBlock -> {
                    pinnedLines.add(line)
                    if (t.startsWith("Strictly preserve the above")) {
                        inContinuityBlock = false
                    }
                }
                t.startsWith("【所属卷/篇章") -> {
                    pinnedLines.add(line)
                }
                else -> {
                    rollingLines.add(line)
                }
            }
        }
        return pinnedLines.joinToString("\n").trim() to rollingLines.joinToString("\n").trim()
    }

    private fun combinePinnedDirectives(vararg blocks: String): String {
        val seen = LinkedHashSet<String>()
        val result = mutableListOf<String>()
        for (block in blocks) {
            val clean = block.trim()
            if (clean.isNotEmpty() && seen.add(clean)) {
                result.add(clean)
            }
        }
        return result.joinToString("\n")
    }

    private fun buildPinnedAndRollingContext(
        pinnedDirectives: String,
        rollingMemory: String,
        tailSummary: String
    ): String = buildString {
        if (pinnedDirectives.isNotBlank()) {
            append(pinnedDirectives.trim())
        }
        if (rollingMemory.isNotBlank()) {
            if (isNotEmpty()) append("\n")
            append(rollingMemory.trim())
        }
        if (tailSummary.isNotBlank()) {
            if (isNotEmpty()) append("\n")
            append(tailSummary.trim())
        }
    }

    private fun extractUncoveredChapterTail(
        chapterText: String,
        coveredShots: List<StoryboardShot>
    ): String {
        if (chapterText.length < 240 || coveredShots.isEmpty()) return ""

        val normBuilder = StringBuilder(chapterText.length)
        val origIndexMap = IntArray(chapterText.length)
        var normLen = 0
        for (i in chapterText.indices) {
            val ch = chapterText[i]
            if (Character.isLetterOrDigit(ch)) {
                normBuilder.append(ch.lowercaseChar())
                origIndexMap[normLen++] = i
            }
        }
        if (normLen < 20) return ""
        val normChapter = normBuilder.toString()

        val anchorCandidates = coveredShots.takeLast(3).flatMap { shot ->
            listOf(shot.dialogue, shot.narration)
                .map { raw ->
                    buildString {
                        for (c in raw) {
                            if (Character.isLetterOrDigit(c)) append(c.lowercaseChar())
                        }
                    }
                }
                .filter { it.length >= 6 }
        }

        var lastCoveredEnd = -1
        for (normAnchor in anchorCandidates) {
            val suffixLen = minOf(normAnchor.length, 16)
            val probe = normAnchor.takeLast(suffixLen)
            val exactPos = normChapter.lastIndexOf(probe)
            if (exactPos >= 0) {
                val endNormIdx = (exactPos + probe.length - 1).coerceIn(0, normLen - 1)
                val endOrigPos = origIndexMap[endNormIdx] + 1
                if (endOrigPos > lastCoveredEnd) {
                    lastCoveredEnd = endOrigPos
                }
                continue
            }

            val tailWindow = normAnchor.takeLast(minOf(normAnchor.length, 28))
            if (tailWindow.length < 6) continue
            val anchorBigrams = HashSet<String>(tailWindow.length)
            for (i in 0 until tailWindow.length - 1) {
                anchorBigrams.add(tailWindow.substring(i, i + 2))
            }
            if (anchorBigrams.isEmpty()) continue

            val winSize = (tailWindow.length + 10).coerceAtMost(normLen)
            val step = (winSize / 3).coerceAtLeast(4)
            var bestScore = 0.0
            var bestEndNorm = -1
            var start = 0
            while (start < normLen) {
                val end = (start + winSize).coerceAtMost(normLen)
                var hits = 0
                val matched = HashSet<String>(anchorBigrams.size)
                for (j in start until end - 1) {
                    val bg = normChapter.substring(j, j + 2)
                    if (bg in anchorBigrams && matched.add(bg)) {
                        hits++
                    }
                }
                val recall = hits.toDouble() / anchorBigrams.size.toDouble()
                if (hits >= 3 && recall >= 0.45 && (recall > bestScore || (recall == bestScore && end > bestEndNorm))) {
                    bestScore = recall
                    bestEndNorm = end
                }
                if (end == normLen) break
                start += step
            }
            if (bestEndNorm > 0) {
                val endOrigPos = origIndexMap[(bestEndNorm - 1).coerceIn(0, normLen - 1)] + 1
                if (endOrigPos > lastCoveredEnd) {
                    lastCoveredEnd = endOrigPos
                }
            }
        }

        if (lastCoveredEnd < 0 || lastCoveredEnd >= chapterText.length - 80) {
            return ""
        }
        return chapterText.substring(lastCoveredEnd).trim()
    }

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
    ): GeneratedScriptBundle {
        val trimmedChapter = chapterText.trim()
        val safeChapterNumber = chapterNumber.coerceAtLeast(1)
        val safeTargetCount = if (targetShotCount <= 0) {
            computeDynamicShotCount(trimmedChapter.length)
        } else {
            targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
        }
        val resolvedTitle = chapterTitle.trim().ifBlank { "第${safeChapterNumber}章" }
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)

        val shotSegments = splitChapterIntoFaithfulSegments(trimmedChapter, safeTargetCount)
        val epId = "ep_${UUID.randomUUID().toString().take(8)}"
        val synopsis = buildObjectiveChapterSynopsis(trimmedChapter)
        val updatedMemory = buildFaithfulMemorySummary(
            previousSummary = previousChapterSummary,
            chapterNumber = safeChapterNumber,
            chapterTitle = resolvedTitle,
            synopsis = synopsis
        )

        val shots = shotSegments.mapIndexed { idx, segment ->
            val (extractedDialogue, preservedNarration) = extractFaithfulDialogueAndNarration(segment)
            val matchedCharacters = CharacterNameMatcher.matchCharactersInText(
                text = segment,
                characters = existingCharacters,
                minLength = 1,
                ignoreCase = true
            )
            val matchedScene = existingScenes.firstOrNull { scene ->
                scene.name.isNotBlank() && segment.contains(scene.name.trim())
            } ?: existingScenes.firstOrNull()

            val hasDialogue = extractedDialogue.isNotBlank()
            val scale = when {
                idx == 0 && !hasDialogue -> ShotScale.WS
                hasDialogue && matchedCharacters.size >= 2 -> ShotScale.OTS
                hasDialogue -> ShotScale.CU
                idx == shotSegments.lastIndex -> ShotScale.WS
                idx % 2 == 1 -> ShotScale.MS
                else -> ShotScale.CU
            }
            val mood = when {
                idx == 0 -> "开篇氛围"
                idx == shotSegments.lastIndex -> "章末余韵"
                hasDialogue -> "人物对白"
                else -> "叙事铺陈"
            }

            val visualBasis = preservedNarration.ifBlank { segment }
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { if (it.length > 120) "${it.take(120)}…" else it }
            val sceneFragment = matchedScene?.let { "，场景：${it.name}（${it.lightingStyle}）" }.orEmpty()
            val characterFragment = if (matchedCharacters.isNotEmpty()) {
                "，出镜人物：${matchedCharacters.joinToString("、") { it.name }}"
            } else {
                ""
            }
            val framingHint = panelFraming(aspect, project.visualStyle)
            val visualPrompt = "$visualBasis$characterFragment$sceneFragment，$framingHint"

            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = epId,
                projectId = project.id,
                shotIndex = idx + 1,
                scale = scale,
                characterIds = matchedCharacters.map { it.id }.distinct(),
                visualPrompt = visualPrompt,
                dialogue = extractedDialogue,
                emotionMood = mood,
                providerId = project.defaultProviderId,
                status = ShotStatus.DRAFT,
                sceneId = matchedScene?.id.orEmpty(),
                narration = preservedNarration
            )
        }

        val episode = Episode(
            id = epId,
            projectId = project.id,
            episodeNumber = safeChapterNumber,
            title = resolvedTitle,
            synopsis = synopsis,
            hookEnding = "",
            storyMemorySummary = updatedMemory,
            sourceNovelText = trimmedChapter
        )

        return GeneratedScriptBundle(
            episode = episode,
            shots = shots,
            storyMemorySummary = updatedMemory,
            usedRemoteLlm = false,
            note = note,
            characters = emptyList(),
            scenes = emptyList()
        )
    }

    private fun splitChapterIntoFaithfulSegments(chapterText: String, targetShotCount: Int): List<String> {
        val cleaned = chapterText.trim()
        if (cleaned.isEmpty()) return emptyList()
        val paragraphs = cleaned.split(Regex("\\n+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        if (paragraphs.size > targetShotCount) {
            return partitionUnitsEvenly(paragraphs, targetShotCount, "\n")
        }
        if (paragraphs.size >= 2) {
            return paragraphs
        }

        val sentences = Regex("[^。！？；.!?\\n]+[。！？；.!?\\n]?")
            .findAll(cleaned)
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (sentences.size >= 2) {
            val count = minOf(sentences.size, targetShotCount)
            return partitionUnitsEvenly(sentences, count, "")
        }
        return listOf(cleaned)
    }

    private fun extractFaithfulDialogueAndNarration(segment: String): Pair<String, String> {
        val quoteRegex = Regex("""[“「『"]([^”」』"\n]+)[”」』"]""")
        val matches = quoteRegex.findAll(segment).toList()
        if (matches.isEmpty()) {
            return "" to segment.trim()
        }

        val dialogue = matches
            .mapNotNull { match ->
                val rawQuote = match.value.trim()
                if (rawQuote.isBlank()) return@mapNotNull null
                val speaker = inferLeadingSpeakerPrefix(segment, match.range.first)
                if (speaker != null && !rawQuote.startsWith("$speaker：") && !rawQuote.startsWith("$speaker:")) {
                    "$speaker：$rawQuote"
                } else {
                    rawQuote
                }
            }
            .joinToString(" ")

        val rawNarration = quoteRegex.replace(segment, " ")
            .replace(Regex("""[:：]\s*(?=[。！？；，、\s]|$)"""), "")
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n{2,}"""), "\n")
            .trim()
            .trimStart('，', '、', '；', ':', '：')
            .trim()

        return dialogue to rawNarration
    }

    private fun inferLeadingSpeakerPrefix(segment: String, quoteStartIdx: Int): String? {
        if (quoteStartIdx <= 0) return null
        val lookbackStart = (quoteStartIdx - 20).coerceAtLeast(0)
        val beforeQuote = segment.substring(lookbackStart, quoteStartIdx)
            .substringAfterLast('\n')
            .substringAfterLast('。')
            .substringAfterLast('！')
            .substringAfterLast('？')
            .substringAfterLast('”')
            .substringAfterLast('」')
            .substringAfterLast('』')
            .trim()
        if (beforeQuote.isEmpty()) return null

        val matched = SPEAKER_ATTRIBUTION_BEFORE_QUOTE_REGEX.find(beforeQuote) ?: return null
        val candidate = matched.groupValues[1].trim()
        if (candidate.length !in 2..6) return null
        if (candidate in LOCAL_BIBLE_STOPWORDS || candidate in SPEAKER_PREFIX_STOPWORDS) return null
        return candidate
    }

    private fun buildObjectiveChapterSynopsis(chapterText: String): String {
        val normalized = chapterText.replace(Regex("\\s+"), " ").trim()
        return if (normalized.length > 100) "${normalized.take(100)}…" else normalized
    }

    private fun buildFaithfulMemorySummary(
        previousSummary: String,
        chapterNumber: Int,
        chapterTitle: String,
        synopsis: String
    ): String {
        val entry = "第${chapterNumber}章《${chapterTitle}》：$synopsis"
        return mergeMemoryWindow(previousSummary, entry, MAX_STORY_MEMORY_CHARS)
    }

    private fun mergeMemoryWindow(
        previousMemory: String,
        newEntry: String,
        maxChars: Int
    ): String {
        val trimmedPrev = previousMemory.trim()
        val trimmedNew = newEntry.trim()
        if (trimmedNew.isBlank()) return trimmedPrev.takeLast(maxChars)
        if (trimmedPrev.isBlank()) return trimmedNew.takeLast(maxChars)
        if (trimmedPrev.contains(trimmedNew)) return trimmedPrev.takeLast(maxChars)
        val merged = "$trimmedPrev\n$trimmedNew"
        return if (merged.length > maxChars) merged.takeLast(maxChars) else merged
    }

    private fun computeDynamicShotCount(charCount: Int): Int {
        if (charCount <= 0) return 6
        return ((charCount + 179) / 180).coerceIn(6, MAX_SHOTS_PER_CHAPTER)
    }

    private fun extractFaithfulSegmentTitle(segment: String, episodeNumber: Int): String {
        val firstLine = segment.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        if (firstLine.startsWith("第") && firstLine.length in 3..32) {
            return firstLine
        }
        val cleanSnippet = firstLine
            .replace(Regex("[“”「」『』\"'\\s]+"), "")
            .take(14)
        return if (cleanSnippet.isNotBlank()) {
            "第${episodeNumber}章：$cleanSnippet"
        } else {
            "第${episodeNumber}章"
        }
    }

    private fun parseSplitNovelBundle(raw: String, alreadyExtracted: Boolean = false): SplitNovelBundle {
        val cleaned = (if (alreadyExtracted) raw else extractJsonPayload(raw)).trim()
        if (cleaned.startsWith("[")) {
            val list = lenientJson.decodeFromString<List<SplitNovelEpisodeItem>>(cleaned)
            return SplitNovelBundle(episodes = list)
        }
        return lenientJson.decodeFromString<SplitNovelBundle>(cleaned)
    }

    private fun buildOfflineSplitEpisodes(
        project: DramaProject,
        novelText: String,
        count: Int,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        note: String
    ): List<GeneratedScriptResult> {
        val newCharacters = if (characters.isEmpty()) {
            buildDefaultOfflineCharacters(project.id, project.genre)
        } else {
            emptyList()
        }
        val activeCharacters = if (characters.isNotEmpty()) characters else newCharacters

        val newScenes = if (scenes.isEmpty()) {
            buildDefaultOfflineScenes(project.id, project.genre)
        } else {
            emptyList()
        }
        val activeScenes = if (scenes.isNotEmpty()) scenes else newScenes

        val segments = segmentNovelText(novelText, count)
        val results = mutableListOf<GeneratedScriptResult>()
        var runningMemory = ""

        segments.forEachIndexed { idx, segment ->
            val epNum = idx + 1
            val epId = "ep_${UUID.randomUUID().toString().take(8)}"
            val epTitle = extractFaithfulSegmentTitle(segment, epNum)
            val objectiveSynopsis = buildObjectiveChapterSynopsis(segment)

            runningMemory = buildFaithfulMemorySummary(
                previousSummary = runningMemory,
                chapterNumber = epNum,
                chapterTitle = epTitle,
                synopsis = objectiveSynopsis
            )

            val shots = buildOfflineSplitShots(
                epId = epId,
                project = project,
                segment = segment,
                activeCharacters = activeCharacters,
                activeScenes = activeScenes
            )

            val episode = Episode(
                id = epId,
                projectId = project.id,
                episodeNumber = epNum,
                title = epTitle,
                synopsis = objectiveSynopsis,
                hookEnding = "",
                storyMemorySummary = runningMemory,
                sourceNovelText = segment
            )

            results.add(
                GeneratedScriptResult(
                    episode = episode,
                    shots = shots,
                    storyMemorySummary = runningMemory,
                    usedRemoteLlm = false,
                    note = note,
                    characters = if (idx == 0) newCharacters else emptyList(),
                    scenes = if (idx == 0) newScenes else emptyList()
                )
            )
        }
        return results
    }

    private fun segmentNovelText(novelText: String, count: Int): List<String> {
        val cleaned = novelText.trim()
        if (count <= 1) return listOf(cleaned)

        val paragraphs = cleaned.split(Regex("\\n+"))
            .map { it.trim() }
            .filter { it.isNotBlank() }

        if (paragraphs.size >= count) {
            return partitionUnitsEvenly(paragraphs, count, "\n")
        }

        val sentences = Regex("[^。！？；.!?\n]+[。！？；.!?\n]?")
            .findAll(cleaned)
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
            .toList()

        if (sentences.size >= count) {
            return partitionUnitsEvenly(sentences, count, "")
        }

        if (cleaned.length >= count) {
            return (0 until count).map { idx ->
                var start = idx * cleaned.length / count
                var end = (idx + 1) * cleaned.length / count
                if (start > 0 && start < cleaned.length && Character.isLowSurrogate(cleaned[start])) {
                    start++
                }
                if (end > start && end < cleaned.length && Character.isLowSurrogate(cleaned[end])) {
                    end++
                }
                if (start >= end) {
                    cleaned
                } else {
                    cleaned.substring(start, end).trim().ifBlank { cleaned }
                }
            }
        }
        return List(count) { cleaned }
    }

    private fun partitionUnitsEvenly(units: List<String>, count: Int, joiner: String): List<String> {
        val totalUnits = units.size
        val totalChars = units.sumOf { it.length }.coerceAtLeast(1)
        val result = ArrayList<String>(count)
        var cursor = 0
        var consumedChars = 0

        for (bucket in 0 until count) {
            val remainingBuckets = count - bucket
            if (remainingBuckets == 1) {
                result.add(units.subList(cursor, totalUnits).joinToString(joiner))
                break
            }
            val targetCumulativeChars = ((bucket + 1).toDouble() / count.toDouble()) * totalChars
            val maxEndExclusive = totalUnits - (remainingBuckets - 1)
            var end = cursor + 1
            var bucketChars = units[cursor].length
            while (end < maxEndExclusive) {
                val nextChars = units[end].length
                val currentDiff = kotlin.math.abs((consumedChars + bucketChars) - targetCumulativeChars)
                val nextDiff = kotlin.math.abs((consumedChars + bucketChars + nextChars) - targetCumulativeChars)
                if (nextDiff <= currentDiff) {
                    bucketChars += nextChars
                    end++
                } else {
                    break
                }
            }
            consumedChars += bucketChars
            result.add(units.subList(cursor, end).joinToString(joiner))
            cursor = end
        }
        return result
    }

    private fun buildOfflineSplitShots(
        epId: String,
        project: DramaProject,
        segment: String,
        activeCharacters: List<CharacterAsset>,
        activeScenes: List<SceneAsset>
    ): List<StoryboardShot> {
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)
        val targetCount = computeDynamicShotCount(segment.length).coerceIn(4, 24)
        val shotSegments = splitChapterIntoFaithfulSegments(segment, targetCount)
            .ifEmpty { listOf(segment.trim()) }

        return shotSegments.mapIndexed { idx, piece ->
            val (extractedDialogue, preservedNarration) = extractFaithfulDialogueAndNarration(piece)
            val matchedCharacters = activeCharacters.filter { ch ->
                ch.name.isNotBlank() && piece.contains(ch.name.trim())
            }.ifEmpty { listOfNotNull(activeCharacters.firstOrNull()) }
            val boundScene = activeScenes.firstOrNull { sc ->
                sc.name.isNotBlank() && piece.contains(sc.name.trim())
            } ?: activeScenes[idx % activeScenes.size]

            val hasDialogue = extractedDialogue.isNotBlank()
            val scale = when {
                idx == 0 && !hasDialogue -> ShotScale.WS
                hasDialogue && matchedCharacters.size >= 2 -> ShotScale.OTS
                hasDialogue -> ShotScale.CU
                idx == shotSegments.lastIndex -> ShotScale.WS
                idx % 2 == 1 -> ShotScale.MS
                else -> ShotScale.CU
            }
            val mood = when {
                idx == 0 -> "开篇氛围"
                idx == shotSegments.lastIndex -> "章末余韵"
                hasDialogue -> "人物对白"
                else -> "叙事铺陈"
            }
            val visualBasis = preservedNarration.ifBlank { piece }
                .replace(Regex("\\s+"), " ")
                .trim()
                .let { if (it.length > 100) "${it.take(100)}…" else it }
            val charNames = matchedCharacters.joinToString("、") { it.name }
            val charHint = if (charNames.isNotBlank()) "，出镜人物：$charNames" else ""

            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = epId,
                projectId = project.id,
                shotIndex = idx + 1,
                scale = scale,
                characterIds = matchedCharacters.map { it.id }.distinct(),
                visualPrompt = "$visualBasis$charHint，场景：${boundScene.name}（${boundScene.lightingStyle}），${panelFraming(aspect, project.visualStyle)}",
                dialogue = extractedDialogue,
                emotionMood = mood,
                providerId = project.defaultProviderId,
                status = ShotStatus.DRAFT,
                sceneId = boundScene.id,
                narration = preservedNarration
            )
        }
    }

    private fun buildOfflineEpisodeContinuation(
        project: DramaProject,
        nextEpisodeNumber: Int,
        latestEpisode: Episode?,
        previousMemorySummary: String,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        previousLastShot: StoryboardShot?,
        sourceNovelText: String = "",
        targetShotCount: Int = 0,
        note: String
    ): GeneratedScriptResult {
        val aspect = ComicAspectRatio.fromRatio(project.aspectRatio)
        val trimmedSource = sourceNovelText.trim()
        if (trimmedSource.isNotEmpty()) {
            val resolvedCount = if (targetShotCount > 0) {
                targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
            } else {
                computeDynamicShotCount(trimmedSource.length)
            }
            val bundle = buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = nextEpisodeNumber,
                chapterTitle = extractFaithfulSegmentTitle(trimmedSource, nextEpisodeNumber),
                chapterText = trimmedSource,
                existingCharacters = characters,
                existingScenes = scenes,
                previousChapterSummary = previousMemorySummary,
                targetShotCount = resolvedCount,
                note = note
            )
            return GeneratedScriptResult(
                episode = bundle.episode,
                shots = bundle.shots,
                storyMemorySummary = bundle.storyMemorySummary,
                usedRemoteLlm = false,
                note = bundle.note,
                characters = bundle.characters,
                scenes = bundle.scenes
            )
        }

        val newCharacters = if (characters.isEmpty()) {
            buildDefaultOfflineCharacters(project.id, project.genre)
        } else {
            emptyList()
        }
        val activeCharacters = if (characters.isNotEmpty()) characters else newCharacters

        val newScenes = if (scenes.isEmpty()) {
            buildDefaultOfflineScenes(project.id, project.genre)
        } else {
            emptyList()
        }
        val activeScenes = if (scenes.isNotEmpty()) scenes else newScenes

        val lead = activeCharacters.firstOrNull()
        val foil = activeCharacters.getOrNull(1) ?: lead
        val leadName = lead?.name ?: "主角"
        val foilName = foil?.name ?: "同行人物"
        val leadOutfitHint = lead?.outfitState?.trim()?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()

        val prevHook = latestEpisode?.hookEnding?.trim().orEmpty()
            .ifBlank { previousLastShot?.dialogue?.trim().orEmpty() }
            .ifBlank { latestEpisode?.synopsis?.trim().orEmpty() }
            .ifBlank { project.logline.trim().ifBlank { project.title.trim().ifBlank { "本作品" } } }
        val prevShotVisualHint = previousLastShot?.visualPrompt?.trim()?.take(48).orEmpty()

        val epId = "ep_${UUID.randomUUID().toString().take(8)}"
        val epTitle = "第${nextEpisodeNumber}章：承接「${prevHook.take(14)}」"
        val epSynopsis = "承接上章「$prevHook」，${leadName}${leadOutfitHint}与${foilName}在原有空间脉络下继续推进剧情。"
        val updatedMemory = buildUpdatedMemorySummary(
            previousMemory = previousMemorySummary,
            episodeNumber = nextEpisodeNumber,
            title = epTitle,
            synopsis = epSynopsis,
            hookEnding = ""
        )

        val shotCount = if (targetShotCount > 0) targetShotCount.coerceIn(1, MAX_SHOTS_PER_CHAPTER) else 4
        val baseBeats = listOf(
            Pair(
                ShotScale.WS,
                "承接上章「$prevHook」${if (prevShotVisualHint.isNotBlank()) "（衔接末镜：$prevShotVisualHint）" else ""}：${leadName}${leadOutfitHint}停步观察四周环境"
            ),
            Pair(
                ShotScale.OTS,
                "过肩镜头（OTS）：${leadName}${leadOutfitHint}与${foilName}沿180°轴线相对而立，神情凝重交换信息"
            ),
            Pair(
                ShotScale.CU,
                "特写镜头（CU）：${foilName}微微抬眼注视${leadName}，细节动作显露内心波澜"
            ),
            Pair(
                ShotScale.MS,
                "中景跟拍（MS）：${leadName}${leadOutfitHint}收敛神色转身迈步，自然过渡到下一段落"
            )
        )
        val baseNarrations = listOf(
            "承接上章「$prevHook」，${leadName}站在原地片刻，目光扫过眼前的动静。",
            "${leadName}与${foilName}四目相对，空气一时安静下来。",
            "${foilName}神色微动，似乎意识到了局势的细微变化。",
            "${leadName}没有多言，收好随身物件，缓缓向通道深处走去。"
        )
        val baseMoods = listOf("承接铺陈", "凝重对峙", "细微情绪", "章末余韵")

        val shots = (0 until shotCount).map { idx ->
            val (scale, promptCore) = baseBeats[idx % baseBeats.size]
            val boundScene = activeScenes[idx % activeScenes.size]
            val charIds = if (scale == ShotScale.OTS) {
                listOfNotNull(lead?.id, foil?.id).distinct()
            } else {
                when (idx % 3) {
                    0 -> listOfNotNull(lead?.id)
                    1 -> listOfNotNull(foil?.id ?: lead?.id)
                    else -> listOfNotNull(lead?.id, foil?.id).distinct()
                }
            }
            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = epId,
                projectId = project.id,
                shotIndex = idx + 1,
                scale = scale,
                characterIds = charIds,
                visualPrompt = "$promptCore，场景：${boundScene.name}（${boundScene.lightingStyle}），${panelFraming(aspect, project.visualStyle)}",
                dialogue = "",
                emotionMood = baseMoods[idx % baseMoods.size],
                providerId = project.defaultProviderId,
                status = ShotStatus.DRAFT,
                sceneId = boundScene.id,
                narration = baseNarrations[idx % baseNarrations.size]
            )
        }

        val episode = Episode(
            id = epId,
            projectId = project.id,
            episodeNumber = nextEpisodeNumber,
            title = epTitle,
            synopsis = epSynopsis,
            hookEnding = "",
            storyMemorySummary = updatedMemory,
            sourceNovelText = trimmedSource
        )

        return GeneratedScriptResult(
            episode = episode,
            shots = shots,
            storyMemorySummary = updatedMemory,
            usedRemoteLlm = false,
            note = note,
            characters = newCharacters,
            scenes = newScenes
        )
    }

    private fun buildUpdatedMemorySummary(
        previousMemory: String,
        episodeNumber: Int,
        title: String,
        synopsis: String,
        hookEnding: String
    ): String {
        val tail = hookEnding.trim().takeIf { it.isNotEmpty() }?.let { "；余韵：$it" }.orEmpty()
        val currentEntry = "第${episodeNumber}章《${title}》：${synopsis}$tail"
        return mergeMemoryWindow(previousMemory, currentEntry, MAX_STORY_MEMORY_CHARS)
    }

    suspend fun extractStoryBible(
        config: LlmModelConfig,
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): Result<String> = extractStoryBibleWithNames(
        config, title, genre, sampledNovelText, sampledNovelText, budgetGate
    ).map { it.text }

    @Serializable
    internal data class StoryBibleCharacterEntry(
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
    internal data class StoryBibleSceneEntry(
        val name: String = "",
        val environmentPrompt: String = "",
        val lightingStyle: String = ""
    )

    @Serializable
    private data class StoryBibleJsonPayload(
        val worldSummary: String = "",
        val mainPlot: String = "",
        val keyObjects: List<String> = emptyList(),
        val newCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val updatedCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val characters: List<StoryBibleCharacterEntry> = emptyList(),
        val scenes: List<StoryBibleSceneEntry> = emptyList()
    )

    internal data class StoryBibleExtraction(
        val text: String,
        val names: List<String>,
        val local: Boolean,
        val newCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val updatedCharacters: List<StoryBibleCharacterEntry> = emptyList(),
        val scenes: List<StoryBibleSceneEntry> = emptyList()
    )

    internal suspend fun extractStoryBibleWithNames(
        config: LlmModelConfig?,
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        sourceText: String,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null,
        existingCharacters: List<CharacterAsset> = emptyList()
    ): Result<StoryBibleExtraction> {
        val trimmedSample = sampledNovelText.trim()
        fun localResult(): Result<StoryBibleExtraction> {
            val localNames = NovelCharacterNameExtractor.rankedNames(sourceText)
            return Result.success(
                StoryBibleExtraction(
                    text = buildLocalStoryBible(title, genre, sourceText, localNames),
                    names = localNames,
                    local = true
                )
            )
        }
        if (config == null || config.apiKey.isBlank() || config.baseUrl.isBlank() || trimmedSample.isEmpty()) {
            return localResult()
        }

        return try {
            val endpoint = scriptEndpoint(config)

            val boundedSample = if (trimmedSample.length > MAX_STORY_BIBLE_SAMPLE_CHARS) {
                val headLen = MAX_STORY_BIBLE_SAMPLE_CHARS * 2 / 3
                val tailLen = MAX_STORY_BIBLE_SAMPLE_CHARS - headLen
                "${trimmedSample.take(headLen)}\n……（中间略）……\n${trimmedSample.takeLast(tailLen)}"
            } else {
                trimmedSample
            }

            val existingCharsBlock = if (existingCharacters.isEmpty()) {
                "无（当前为首次建档）"
            } else {
                existingCharacters.joinToString("\n") { ch ->
                    val aliasText = ch.aliases.takeIf { it.isNotEmpty() }?.joinToString("、")?.let { "；别名：$it" }.orEmpty()
                    val role = ch.roleTag.trim().ifBlank { "待确认" }
                    "- ${ch.name.trim()}（层级：${ch.roleTier.name}；身份：$role$aliasText）"
                }
            }

            val systemPrompt = """
                你是长篇小说漫画改编的世界观总策划。请严格依据小说采样文本提取《故事圣经（Story Bible）》，只输出一个合法 JSON 对象，不要输出 Markdown 代码围栏或思考过程。
                JSON 结构如下：
                {
                  "worldSummary": "时代背景、地理空间规则与自然视觉基调（简洁中文）",
                  "mainPlot": "原著核心主线推进与伏笔线索（简洁中文）",
                  "keyObjects": ["关键道具或信物名称"],
                  "newCharacters": [
                    {
                      "name": "原文出现的完整正式姓名",
                      "aliases": ["原文中明确指代同一人物的昵称/字号/头衔简称"],
                      "roleTag": "简短身份定位",
                      "tier": "MAIN|SUPPORTING|MINOR",
                      "isNamedIndividual": true,
                      "staticAppearance": "原文描写的稳定外貌特征（年龄、五官、发型、体态；未提及留空）",
                      "dynamicWardrobe": "原文描写的典型服饰造型（未提及留空）",
                      "personalityOrRelation": "性格与主要人物关系（简洁中文）",
                      "evidenceQuote": "直接摘自原文的一句证据短句"
                    }
                  ],
                  "updatedCharacters": [
                    {
                      "name": "已有角色列表中的正式姓名",
                      "aliases": ["本段新增的称谓或别名"],
                      "roleTag": "如本段明确了更准确的身份定位可填写，否则留空",
                      "tier": "MAIN|SUPPORTING|MINOR",
                      "isNamedIndividual": true,
                      "staticAppearance": "本段补充的稳定外貌细节，无则留空",
                      "dynamicWardrobe": "本段补充的服饰细节，无则留空",
                      "personalityOrRelation": "本段新增的关系或性格线索，无则留空",
                      "evidenceQuote": "直接摘自原文的一句证据短句"
                    }
                  ],
                  "scenes": [
                    {
                      "name": "原文出现的具体地点/场景名",
                      "environmentPrompt": "空间布局与陈设特征",
                      "lightingStyle": "时间与自然光影基调"
                    }
                  ]
                }
                提取铁律：
                1. 严格区分 newCharacters 与 updatedCharacters：已在“已有角色列表”中的人物（包括通过别名或简称出现）必须放入 updatedCharacters，不得重复放入 newCharacters；
                2. 只收录具有明确姓名的独立人物（isNamedIndividual = true）；路人、黑衣人、侍卫、人群、叙述词或无名配角请过滤掉或标为 tier="MINOR"、isNamedIndividual=false；
                3. 严禁杜撰原著不存在的人物或设定，每个角色必须给出原文可核对的 evidenceQuote；
                4. 无明确姓名或无新增内容时对应数组输出空数组 []。
            """.trimIndent()

            val userPrompt = """
                作品：《${title.trim().ifBlank { "未命名作品" }}》
                题材：${genre.label}
                已有角色列表：
                $existingCharsBlock
                小说采样内容：
                $boundedSample
            """.trimIndent()

            val body = scriptRequestBody(config, config.temperature.toDouble().coerceIn(0.1, 0.5), 3072) {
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

            val resp = postScriptRequest(budgetGate, config, endpoint, body, "故事圣经提炼")
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "世界观提炼返回非 JSON 对象响应", resp.body)
            val rawContent = extractScriptResponseText(respJson, scriptProtocolFor(config))
            val cleaned = stripReasoningThinkBlocks(rawContent).trim()
            if (cleaned.isBlank()) {
                localResult()
            } else {
                val structured = parseStoryBibleJson(cleaned, sourceText, existingCharacters)
                if (structured != null) {
                    Result.success(structured)
                } else {
                    // Legacy plain-text LLM reply fallback: do NOT mix regex localNames into remote success.
                    val listed = NovelCharacterNameExtractor.namesFromSummary(cleaned, sourceText)
                    Result.success(StoryBibleExtraction(cleaned, listed, local = false))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            Result.failure(be)
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) Result.failure(err) else localResult()
        }
    }

    private fun parseStoryBibleJson(
        cleaned: String,
        sourceText: String,
        existingCharacters: List<CharacterAsset>
    ): StoryBibleExtraction? {
        if (!cleaned.contains('{')) return null
        val extracted = extractJsonPayloadWithStatus(cleaned)
        val payload = runCatching {
            lenientJson.decodeFromString<StoryBibleJsonPayload>(extracted.json)
        }.getOrNull() ?: return null
        val hasStructuredSignal = payload.worldSummary.isNotBlank() ||
            payload.mainPlot.isNotBlank() ||
            payload.keyObjects.isNotEmpty() ||
            payload.newCharacters.isNotEmpty() ||
            payload.updatedCharacters.isNotEmpty() ||
            payload.characters.isNotEmpty() ||
            payload.scenes.isNotEmpty()
        if (!hasStructuredSignal) return null

        val normalizedSource = sourceText.replace(STORY_BIBLE_QUOTE_STRIP_REGEX, "").lowercase()
        val existingIndex = CharacterNameMatcher.buildUniqueNameIndex(existingCharacters)
        val existingById = existingCharacters.associateBy { it.id }

        fun isValidCharacterName(name: String): Boolean {
            val trimmed = name.trim()
            if (trimmed.isEmpty() || trimmed.length > 20) return false
            if (trimmed in STORY_BIBLE_INVALID_NAMES) return false
            if (NovelCharacterNameExtractor.isNarrativeFragment(trimmed)) return false
            return true
        }

        fun isEvidenceGrounded(entry: StoryBibleCharacterEntry, name: String, aliases: List<String>, requireInSource: Boolean): Boolean {
            val nameGrounded = CharacterNameMatcher.containsBoundarySafe(sourceText, name, ignoreCase = true) ||
                aliases.any { CharacterNameMatcher.containsBoundarySafe(sourceText, it, ignoreCase = true) }
            val quoteClean = entry.evidenceQuote.replace(STORY_BIBLE_QUOTE_STRIP_REGEX, "").lowercase()
            val quoteGrounded = quoteClean.length >= 4 && normalizedSource.contains(quoteClean)
            if (requireInSource) {
                return nameGrounded || quoteGrounded
            }
            // For updates matching an existing character, accept if either quote/name matches source or quote was omitted.
            return nameGrounded || quoteGrounded || entry.evidenceQuote.isBlank()
        }

        val updatedByKey = LinkedHashMap<String, StoryBibleCharacterEntry>()
        fun recordUpdated(
            canonical: String,
            raw: StoryBibleCharacterEntry,
            rawName: String,
            aliases: List<String>,
            tierOverride: String = raw.tier
        ) {
            val canonKey = normalizeAssetKeyForMatch(canonical)
            if (canonKey.isEmpty()) return
            val extraAliases = CharacterNameMatcher.normalizeAliases(
                canonical,
                aliases + if (normalizeAssetKeyForMatch(rawName) != canonKey) listOf(rawName) else emptyList()
            ).filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
            val normalizedIncoming = raw.copy(name = canonical, tier = tierOverride, aliases = extraAliases)
            val existing = updatedByKey[canonKey]
            if (existing == null) {
                updatedByKey[canonKey] = normalizedIncoming
            } else {
                val prevTier = CharacterRoleTier.fromRaw(existing.tier, fallback = CharacterRoleTier.SUPPORTING)
                val nextTier = CharacterRoleTier.fromRaw(normalizedIncoming.tier, fallback = prevTier)
                val mergedTier = when {
                    existing.tier.isBlank() -> normalizedIncoming.tier
                    normalizedIncoming.tier.isBlank() -> existing.tier
                    nextTier.priority > prevTier.priority -> nextTier.name
                    else -> prevTier.name
                }
                updatedByKey[canonKey] = existing.copy(
                    aliases = CharacterNameMatcher.normalizeAliases(canonical, existing.aliases + extraAliases)
                        .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) },
                    roleTag = existing.roleTag.ifBlank { normalizedIncoming.roleTag },
                    tier = mergedTier,
                    staticAppearance = existing.staticAppearance.ifBlank { normalizedIncoming.staticAppearance },
                    dynamicWardrobe = existing.dynamicWardrobe.ifBlank { normalizedIncoming.dynamicWardrobe },
                    personalityOrRelation = existing.personalityOrRelation.ifBlank { normalizedIncoming.personalityOrRelation },
                    evidenceQuote = existing.evidenceQuote.ifBlank { normalizedIncoming.evidenceQuote }
                )
            }
        }

        payload.updatedCharacters.forEach { raw ->
            val name = raw.name.trim()
            if (!raw.isNamedIndividual || !isValidCharacterName(name)) return@forEach
            val aliases = CharacterNameMatcher.normalizeAliases(name, raw.aliases)
                .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
            val matchedExistingId = existingIndex[normalizeAssetKeyForMatch(name)]
                ?: aliases.firstNotNullOfOrNull { existingIndex[normalizeAssetKeyForMatch(it)] }
            if (matchedExistingId != null) {
                if (!isEvidenceGrounded(raw, name, aliases, requireInSource = false)) return@forEach
                val canonical = existingById[matchedExistingId]?.name ?: name
                recordUpdated(canonical, raw, name, aliases)
            }
        }

        val cleanedNew = mutableListOf<StoryBibleCharacterEntry>()
        val newSeenKeys = mutableSetOf<String>()
        (payload.newCharacters + payload.characters).forEach { raw ->
            val name = raw.name.trim()
            if (!raw.isNamedIndividual || !isValidCharacterName(name)) return@forEach
            val tier = CharacterRoleTier.fromRaw(raw.tier, fallback = CharacterRoleTier.SUPPORTING)
            if (tier == CharacterRoleTier.MINOR) return@forEach
            val aliases = CharacterNameMatcher.normalizeAliases(name, raw.aliases)
                .filterNot { NovelCharacterNameExtractor.isNarrativeFragment(it) }
            if (!isEvidenceGrounded(raw, name, aliases, requireInSource = true)) return@forEach

            val key = normalizeAssetKeyForMatch(name)
            val existingId = existingIndex[key]
                ?: aliases.firstNotNullOfOrNull { existingIndex[normalizeAssetKeyForMatch(it)] }
            if (existingId != null) {
                // Reroute existing character accidentally emitted in newCharacters to updatedCharacters.
                val canonical = existingById[existingId]?.name ?: name
                recordUpdated(canonical, raw, name, aliases, tierOverride = tier.name)
                return@forEach
            }
            if (key.isEmpty() || !newSeenKeys.add(key)) return@forEach
            cleanedNew.add(raw.copy(name = name, tier = tier.name, aliases = aliases))
        }
        val cleanedUpdated = updatedByKey.values.toList()

        val cleanedScenes = mutableListOf<StoryBibleSceneEntry>()
        val seenSceneKeys = mutableSetOf<String>()
        payload.scenes.forEach { raw ->
            val name = raw.name.trim()
            if (name.length < 2 || name.length > 24) return@forEach
            val key = normalizeAssetKeyForMatch(name)
            if (key.isEmpty() || !seenSceneKeys.add(key)) return@forEach
            cleanedScenes.add(
                raw.copy(
                    name = name,
                    environmentPrompt = raw.environmentPrompt.trim(),
                    lightingStyle = raw.lightingStyle.trim()
                )
            )
        }

        val summaryText = buildString {
            val listedCharacters = (cleanedNew + cleanedUpdated)
            if (listedCharacters.isNotEmpty()) {
                append("【核心人物】")
                append(listedCharacters.joinToString("、") { entry ->
                    val tier = CharacterRoleTier.fromRaw(entry.tier, CharacterRoleTier.SUPPORTING)
                    val details = buildList {
                        add(tier.label)
                        entry.aliases.takeIf { it.isNotEmpty() }?.let { add("别名：${it.joinToString("/")}") }
                        entry.roleTag.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                        entry.personalityOrRelation.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    }.joinToString("；")
                    "${entry.name}（$details）"
                })
            } else {
                append("【核心人物】未提及")
            }
            if (payload.worldSummary.isNotBlank()) {
                append("\n【时代与世界观】").append(payload.worldSummary.trim())
            }
            val plotParts = buildList {
                payload.mainPlot.trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                payload.keyObjects.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                    .takeIf { it.isNotEmpty() }?.let { add("关键物件：${it.joinToString("、")}") }
            }
            if (plotParts.isNotEmpty()) {
                append("\n【主线脉络与关键物件】").append(plotParts.joinToString("；"))
            }
        }.trim()

        return StoryBibleExtraction(
            text = summaryText,
            names = cleanedNew.map { it.name }.distinct(),
            local = false,
            newCharacters = cleanedNew,
            updatedCharacters = cleanedUpdated,
            scenes = cleanedScenes
        )
    }

    private fun buildLocalStoryBible(
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        detectedNames: List<String>
    ): String {
        val safeTitle = title.trim().ifBlank { "未命名作品" }
        val eraSetting = when (genre) {
            DramaGenre.ANCIENT_MYSTERY -> "古代历史与悬疑探案背景，青砖古街、府衙公堂与自然烛火夜雨质感"
            DramaGenre.CYBER_SCI_FI -> "近未来科幻世界观，冷峻都市空间与精密科技质感"
            DramaGenre.AI_COMIC -> "幻想与异能世界观，宏大场景层次与鲜明视觉风格"
            DramaGenre.DOMINEERING_CEO -> "现代都市与商业职场背景，写实建筑空间与克制光影"
            DramaGenre.GOD_OF_WAR -> "现代都市与人物成长背景，写实空间调度与沉稳叙事氛围"
            else -> "原著世界观，自然光影与连贯叙事节奏"
        }

        val characterLine = if (detectedNames.isNotEmpty()) {
            detectedNames.take(5).joinToString("、")
        } else {
            "本批未识别到明确姓名，可继续提取后续章节或手动添加角色"
        }

        val excerpt = localStoryExcerpt(sampledNovelText).ifBlank { "原文暂无可摘录内容" }
        return buildString {
            appendLine("【本地规则提取】仅识别部分人物、场景和摘录，请核对原著。")
            appendLine("【作品】《$safeTitle》")
            appendLine("【题材风格参考，非原著设定】${genre.label}：$eraSetting")
            appendLine("【核心人物】$characterLine")
            append("【核心设定与主线】$excerpt")
        }
    }

    internal fun localStoryExcerpt(text: String): String = text.lineSequence().map { it.trim() }
        .filterNot { it.isEmpty() || (it.startsWith("第") && it.length <= 24) }
        .take(3).joinToString(" ").let { if (it.length > 180) "${it.take(180)}…" else it }

    internal fun stripReasoningThinkBlocks(raw: String): String = LlmJsonPayloads.stripReasoningThinkBlocks(raw)
    fun extractJsonPayloadWithStatus(raw: String): ExtractedJsonPayload = LlmJsonPayloads.extractJsonPayloadWithStatus(raw)
    fun extractJsonPayload(raw: String): String = LlmJsonPayloads.extractJsonPayload(raw)

    private fun mapBundleToDomain(
        projectId: String,
        existingCharacters: List<CharacterAsset>,
        existingScenes: List<SceneAsset> = emptyList(),
        defaultProviderId: String,
        bundle: GeneratedStoryboardBundle,
        usedRemote: Boolean,
        note: String
    ): ScriptGenerationOutput {
        val existingNameIndex = CharacterNameMatcher.buildUniqueNameIndex(existingCharacters)
        val existingById = existingCharacters.associateBy { it.id }

        val resolvedBundleCharacters = mutableListOf<CharacterAsset>()
        val seenCharKeys = mutableSetOf<String>()
        bundle.characters.forEachIndexed { idx, item ->
            val trimmedName = item.name.trim()
            if (trimmedName.isBlank()) return@forEachIndexed
            val key = normalizeAssetKeyForMatch(trimmedName)
            if (key.isEmpty() || !seenCharKeys.add(key)) return@forEachIndexed
            val normalizedAliases = CharacterNameMatcher.normalizeAliases(trimmedName, item.aliases)

            val reusedId = existingNameIndex[key]
                ?: existingCharacters.firstOrNull { normalizeAssetKeyForMatch(it.name) == key }?.id
                ?: normalizedAliases.firstNotNullOfOrNull { existingNameIndex[normalizeAssetKeyForMatch(it)] }
            val reused = reusedId?.let { existingById[it] }
            if (reused != null) {
                if (resolvedBundleCharacters.none { it.id == reused.id }) {
                    resolvedBundleCharacters.add(reused)
                }
            } else {
                val alreadyInBundle = CharacterNameMatcher.resolveUniqueCharacterId(trimmedName, resolvedBundleCharacters)
                if (alreadyInBundle != null) return@forEachIndexed
                val roleTag = item.roleTag.trim().ifBlank { if (idx == 0) "主角" else "配角" }
                val roleTier = CharacterRoleTier.fromRaw(
                    item.roleTier.ifBlank { roleTag },
                    fallback = if (idx == 0) CharacterRoleTier.MAIN else CharacterRoleTier.SUPPORTING
                )
                val appearance = item.appearancePrompt.trim()
                    .ifBlank { "${trimmedName}，贴合人物设定的五官与神态" }
                val wardrobe = item.wardrobePrompt.trim()
                    .ifBlank { "${trimmedName}契合时代背景的服饰" }
                resolvedBundleCharacters.add(
                    CharacterAsset(
                        id = "char_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        name = trimmedName,
                        roleTag = roleTag,
                        appearancePrompt = appearance,
                        wardrobePrompt = wardrobe,
                        accentColor = DEFAULT_CHARACTER_COLORS[idx % DEFAULT_CHARACTER_COLORS.size],
                        aliases = normalizedAliases,
                        roleTier = roleTier
                    )
                )
            }
        }

        val allCharactersForMatching = LinkedHashMap<String, CharacterAsset>().apply {
            existingCharacters.forEach { put(it.id, it) }
            resolvedBundleCharacters.forEach { put(it.id, it) }
        }.values.toList()

        val existingScenesByName = LinkedHashMap<String, SceneAsset>()
        existingScenes.forEach { sc ->
            val key = normalizeAssetKeyForMatch(sc.name)
            if (key.isNotEmpty()) {
                existingScenesByName.putIfAbsent(key, sc)
            }
        }

        val parsedScenes = mutableListOf<SceneAsset>()
        val seenSceneKeys = mutableSetOf<String>()
        bundle.scenes.forEach { item ->
            val trimmedName = item.name.trim()
            if (trimmedName.isBlank()) return@forEach
            val key = normalizeAssetKeyForMatch(trimmedName)
            if (key.isEmpty() || !seenSceneKeys.add(key)) return@forEach
            val reusedScene = existingScenesByName[key]
            if (reusedScene != null) {
                parsedScenes.add(reusedScene)
            } else {
                parsedScenes.add(
                    SceneAsset(
                        id = "scene_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        name = trimmedName,
                        environmentPrompt = item.environmentPrompt.trim()
                            .ifBlank { "${trimmedName}，空间布局与陈设" },
                        lightingStyle = item.lightingStyle.trim().ifBlank { "场景光影" }
                    )
                )
            }
        }

        val allScenesForMatching = LinkedHashMap<String, SceneAsset>().apply {
            existingScenes.forEach { put(it.id, it) }
            parsedScenes.forEach { put(it.id, it) }
        }.values.toList()

        val episodes = mutableListOf<Episode>()
        val shots = mutableListOf<StoryboardShot>()
        bundle.episodes.forEachIndexed { idx, epItem ->
            val epId = "ep_${UUID.randomUUID().toString().take(8)}"
            val epNum = if (epItem.episodeNumber > 0) epItem.episodeNumber else idx + 1
            episodes.add(
                Episode(
                    id = epId,
                    projectId = projectId,
                    episodeNumber = epNum,
                    title = epItem.title.trim().ifBlank { "第${epNum}章" },
                    synopsis = epItem.synopsis.trim(),
                    hookEnding = epItem.hookEnding.trim(),
                    storyMemorySummary = epItem.storyMemorySummary.ifBlank { bundle.storyMemorySummary }
                )
            )
            epItem.shots.forEachIndexed { sIdx, sItem ->
                val matchedCharIds = resolveShotCharacterIds(
                    characterName = sItem.characterName,
                    visualPrompt = sItem.visualPrompt,
                    characters = allCharactersForMatching,
                    dialogue = sItem.dialogue,
                    narration = sItem.narration
                )

                val matchedSceneId = resolveSceneId(
                    sceneName = sItem.sceneName,
                    visualPrompt = sItem.visualPrompt,
                    scenes = allScenesForMatching
                )

                shots.add(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = projectId,
                        shotIndex = sIdx + 1,
                        scale = runCatching { ShotScale.valueOf(sItem.scale.trim().uppercase()) }
                            .getOrDefault(ShotScale.MS),
                        characterIds = matchedCharIds,
                        visualPrompt = sItem.visualPrompt,
                        dialogue = sItem.dialogue,
                        emotionMood = sItem.emotionMood,
                            providerId = defaultProviderId,
                        status = ShotStatus.DRAFT,
                        sceneId = matchedSceneId,
                        narration = sItem.narration.trim()
                    )
                )
            }
        }
        return ScriptGenerationOutput(
            episodes = episodes,
            shots = shots,
            usedRemoteLlm = usedRemote,
            note = note,
            characters = resolvedBundleCharacters,
            scenes = parsedScenes
        )
    }

    fun resolveShotCharacterIds(
        characterName: String,
        visualPrompt: String,
        characters: List<CharacterAsset>,
        dialogue: String = "",
        narration: String = ""
    ): List<String> {
        if (characters.isEmpty()) return emptyList()
        val matched = LinkedHashSet<String>()
        val nameIndex = CharacterNameMatcher.buildUniqueNameIndex(characters)
        val rawCharField = characterName.trim()
        if (rawCharField.isNotEmpty()) {
            val tokens = CHARACTER_NAME_DELIMITER_REGEX
                .split(rawCharField)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val normalizedRaw = normalizeAssetKeyForMatch(rawCharField)
            val exactIds = LinkedHashSet<String>()
            nameIndex[normalizedRaw]?.let { exactIds.add(it) }
            tokens.forEach { token ->
                val normToken = normalizeAssetKeyForMatch(token)
                nameIndex[normToken]?.let { exactIds.add(it) }
            }
            if (exactIds.isEmpty()) {
                characters.forEach { ch ->
                    val normName = normalizeAssetKeyForMatch(ch.name)
                    if (ch.name.isNotBlank() && (
                        rawCharField.equals(ch.name.trim(), ignoreCase = true) ||
                            (normName.isNotEmpty() && normName == normalizedRaw) ||
                            tokens.any { token ->
                                token.equals(ch.name.trim(), ignoreCase = true) ||
                                    (normName.isNotEmpty() && normalizeAssetKeyForMatch(token) == normName)
                            }
                        )
                    ) {
                        exactIds.add(ch.id)
                    }
                }
            }
            if (exactIds.isNotEmpty()) {
                matched.addAll(exactIds)
            } else {
                matched.addAll(
                    CharacterNameMatcher.matchCharacterIdsInText(
                        text = rawCharField,
                        characters = characters,
                        minLength = 2,
                        ignoreCase = true
                    )
                )
            }
        }
        val speakerContext = CharacterNameMatcher.stripQuotedSpokenBodies(dialogue)
        val combinedText = buildString {
            if (visualPrompt.isNotBlank()) append(visualPrompt).append('\n')
            if (speakerContext.isNotBlank()) append(speakerContext).append('\n')
            if (narration.isNotBlank()) append(narration)
        }
        if (combinedText.isNotBlank()) {
            matched.addAll(
                CharacterNameMatcher.matchCharacterIdsInText(
                    text = combinedText,
                    characters = characters,
                    minLength = 2,
                    ignoreCase = true
                )
            )
        }
        return matched.toList()
    }

    private fun resolveSceneId(
        sceneName: String,
        visualPrompt: String,
        scenes: List<SceneAsset>
    ): String {
        if (scenes.isEmpty()) return ""
        val target = sceneName.trim()
        val normTarget = normalizeAssetKeyForMatch(target)
        if (target.isNotBlank()) {
            scenes.firstOrNull {
                it.name.equals(target, ignoreCase = true) ||
                    (normTarget.isNotEmpty() && normalizeAssetKeyForMatch(it.name) == normTarget)
            }?.let { return it.id }
            scenes.firstOrNull {
                val normScene = normalizeAssetKeyForMatch(it.name)
                it.name.contains(target, ignoreCase = true) ||
                    target.contains(it.name, ignoreCase = true) ||
                    (normTarget.length >= 2 && normScene.length >= 2 && (normScene.contains(normTarget) || normTarget.contains(normScene)))
            }?.let { return it.id }
        }
        return scenes.firstOrNull { it.name.isNotBlank() && visualPrompt.contains(it.name) }?.id.orEmpty()
    }

    private fun normalizeAssetKeyForMatch(raw: String): String =
        CharacterNameMatcher.normalizeDedupKey(raw)

    private fun buildDefaultOfflineCharacters(
        projectId: String,
        genre: DramaGenre
    ): List<CharacterAsset> {
        return when (genre) {
            DramaGenre.DOMINEERING_CEO -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "沈砚舟",
                    roleTag = "男主",
                    appearancePrompt = "28岁沉稳都市男性，眉目深邃，轮廓立体",
                    wardrobePrompt = "黑色修身西装配深色领带",
                    accentColor = 0xFFFFB800
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "苏晚晴",
                    roleTag = "女主",
                    appearancePrompt = "24岁清冷倔强女性，明眸沉静，气质脱俗",
                    wardrobePrompt = "香槟丝绸礼服外披素色披肩",
                    accentColor = 0xFFEC4899
                )
            )
            DramaGenre.ANCIENT_MYSTERY -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "谢无咎",
                    roleTag = "男主",
                    appearancePrompt = "26岁玄衣大理寺少卿，眉宇凌厉，眼神深沉",
                    wardrobePrompt = "暗纹墨黑飞鱼服配青铜令牌",
                    accentColor = 0xFFFFB800
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "云璃",
                    roleTag = "女主",
                    appearancePrompt = "22岁机敏古装奇女子，束发英气，神色沉静",
                    wardrobePrompt = "朱红刺绣劲装配玉佩短刃",
                    accentColor = 0xFFEA580C
                )
            )
            DramaGenre.CYBER_SCI_FI -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "林渊",
                    roleTag = "男主",
                    appearancePrompt = "25岁赛博觉醒黑客，冷峻锐利，眼眸微泛蓝光",
                    wardrobePrompt = "机能黑金战术风衣与发光神经接口",
                    accentColor = 0xFF06B6D4
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "白霜",
                    roleTag = "对手",
                    appearancePrompt = "26岁财阀安全局冷艳长官，银灰短发，气场凌厉",
                    wardrobePrompt = "纯白高领战术制服与全息单片镜",
                    accentColor = 0xFF8B5CF6
                )
            )
            DramaGenre.AI_COMIC -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "陆燃",
                    roleTag = "男主",
                    appearancePrompt = "19岁国漫高燃少年，碎发飞扬，金瞳炽烈",
                    wardrobePrompt = "黑红流光战甲风衣与星纹护腕",
                    accentColor = 0xFFFFB800
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "洛星河",
                    roleTag = "女主",
                    appearancePrompt = "19岁银发高冷圣女，长发飘逸，星光环绕",
                    wardrobePrompt = "星蓝渐变轻纱礼裙配银色法杖",
                    accentColor = 0xFF38BDF8
                )
            )
            else -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "叶尘",
                    roleTag = "男主",
                    appearancePrompt = "27岁沉稳青年，目光深邃，气质克制",
                    wardrobePrompt = "深色修身风衣与简约配饰",
                    accentColor = 0xFFFFB800
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "顾明轩",
                    roleTag = "配角",
                    appearancePrompt = "29岁都市世家子弟，神色倨傲，衣着考究",
                    wardrobePrompt = "深酒红西装与腕表",
                    accentColor = 0xFFEF4444
                )
            )
        }
    }

    private fun buildDefaultOfflineScenes(
        projectId: String,
        genre: DramaGenre
    ): List<SceneAsset> {
        return when (genre) {
            DramaGenre.DOMINEERING_CEO -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "顶层落地窗办公室",
                    environmentPrompt = "高层建筑顶层办公室，整面落地玻璃俯瞰城市夜景，简洁深色办公桌与现代陈设",
                    lightingStyle = "冷青城市夜景逆光与室内暖光自然平衡"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "水晶宴会大厅",
                    environmentPrompt = "挑高水晶吊灯宴会厅，大理石长廊与宽阔主厅，前后景层次分明",
                    lightingStyle = "暖金主光配合柔和环境轮廓光"
                )
            )
            DramaGenre.ANCIENT_MYSTERY -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "雨夜朱雀古街",
                    environmentPrompt = "青石板湿润反光的古代长安长街，檐下红灯笼随风摇曳，薄雾弥漫的雕花楼阁",
                    lightingStyle = "冷蓝夜雨月光与猩红灯笼暖光交织"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "大理寺密卷公堂",
                    environmentPrompt = "庄严肃穆的古风木质公堂，高悬明镜匾额，案几上陈列密卷烛台与青铜法器",
                    lightingStyle = "摇曳烛火暖橙顶光与深邃暗影对比"
                )
            )
            DramaGenre.CYBER_SCI_FI -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "霓虹雨夜核心算力塔",
                    environmentPrompt = "未来赛博都市高空连廊，巨型全息投影与悬浮数据矩阵，雨水打在金属护栏上泛起冷光",
                    lightingStyle = "赛博青紫霓虹与冷白全息扫描光束"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "地下反抗军全息指挥室",
                    environmentPrompt = "硬核工业风地下掩体，环绕式量子终端屏幕与漂浮星图模型，金属管线交错",
                    lightingStyle = "深蓝冷色调底光配琥珀警报高亮"
                )
            )
            DramaGenre.AI_COMIC -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "浮空秘境广场",
                    environmentPrompt = "云海之上的宏伟玄幻浮空石台，古老符文阵法闪烁微光，远景可见断裂神殿与流云",
                    lightingStyle = "史诗丁达尔自然光与暮紫天际线"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "星辉次元神殿",
                    environmentPrompt = "星河穹顶下的琉璃立柱神殿，悬浮水晶法阵与流动星尘，空间纵深感强",
                    lightingStyle = "星蓝流光与金色微粒自然过渡"
                )
            )
            else -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "雨夜大厦正门",
                    environmentPrompt = "现代都市建筑正门广场，细雨映出湿润地面倒影，广场远近层次分明",
                    lightingStyle = "冷青夜色与暖色门廊灯光自然对比"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "高层议事大厅",
                    environmentPrompt = "宽敞沉稳的现代议事大厅，长桌与巨幅落地窗，层次分明的空间布局",
                    lightingStyle = "自然顶光与柔和阴影"
                )
            )
        }
    }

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
    ): ScriptGenerationOutput {
        val aspect = ComicAspectRatio.fromRatio(aspectRatio)
        val generatedCharacters = if (characters.isEmpty()) {
            buildDefaultOfflineCharacters(projectId, genre)
        } else {
            emptyList()
        }
        val activeCharacters = if (characters.isNotEmpty()) characters else generatedCharacters
        val generatedScenes = buildDefaultOfflineScenes(projectId, genre)

        val leadName = activeCharacters.firstOrNull()?.name ?: "主角"
        val foilName = activeCharacters.getOrNull(1)?.name ?: "同行人物"
        val leadId = activeCharacters.firstOrNull()?.id
        val foilId = activeCharacters.getOrNull(1)?.id
        val safeTitle = title.trim().ifBlank { "本作品" }
        val rawPremise = premise.trim().ifBlank { safeTitle }

        val safeEpCount = episodeCount.coerceIn(1, MAX_EPISODES_PER_REQUEST)
        val totalShotsInEp = shotsPerEpisode.coerceIn(1, MAX_SHOTS_PER_CHAPTER)
        val episodeSegments = segmentNovelText(rawPremise, safeEpCount)

        val episodes = mutableListOf<Episode>()
        val shots = mutableListOf<StoryboardShot>()

        for (epIdx in 1..safeEpCount) {
            val epId = "ep_${UUID.randomUUID().toString().take(8)}"
            val epSegment = episodeSegments.getOrElse(epIdx - 1) { rawPremise }
            val epTitle = extractFaithfulSegmentTitle(epSegment, epIdx)
            val epSynopsis = buildObjectiveChapterSynopsis(epSegment)
            episodes.add(
                Episode(
                    id = epId,
                    projectId = projectId,
                    episodeNumber = epIdx,
                    title = epTitle,
                    synopsis = epSynopsis,
                    hookEnding = "",
                    sourceNovelText = epSegment
                )
            )

            val rawPieces = splitChapterIntoFaithfulSegments(epSegment, totalShotsInEp)
            for (sIdx in 0 until totalShotsInEp) {
                val piece = rawPieces.getOrNull(sIdx).orEmpty()
                val (extractedDialogue, preservedNarration) = if (piece.isNotBlank()) {
                    extractFaithfulDialogueAndNarration(piece)
                } else {
                    "" to epSynopsis
                }
                val hasDialogue = extractedDialogue.isNotBlank()
                val scale = when {
                    sIdx == 0 && !hasDialogue -> ShotScale.WS
                    hasDialogue -> if (sIdx % 2 == 0) ShotScale.OTS else ShotScale.CU
                    sIdx == totalShotsInEp - 1 -> ShotScale.WS
                    sIdx % 2 == 1 -> ShotScale.MS
                    else -> ShotScale.CU
                }
                val mentionedChars = activeCharacters.filter { ch ->
                    ch.name.isNotBlank() && piece.contains(ch.name.trim())
                }
                val charIds = if (mentionedChars.isNotEmpty()) {
                    mentionedChars.map { it.id }.distinct()
                } else if (scale == ShotScale.OTS) {
                    listOfNotNull(leadId, foilId).distinct()
                } else {
                    when (sIdx % 3) {
                        0 -> listOfNotNull(leadId)
                        1 -> listOfNotNull(foilId ?: leadId)
                        else -> listOfNotNull(leadId, foilId).distinct()
                    }
                }
                val boundScene = generatedScenes[sIdx % generatedScenes.size]
                val visualBasis = preservedNarration.ifBlank { piece }.ifBlank { epSynopsis }
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .let { if (it.length > 96) "${it.take(96)}…" else it }
                val actorLabel = if (mentionedChars.isNotEmpty()) {
                    mentionedChars.joinToString("、") { it.name }
                } else if (sIdx % 3 == 1) {
                    foilName
                } else {
                    leadName
                }
                val mood = when {
                    sIdx == 0 -> "开篇氛围"
                    sIdx == totalShotsInEp - 1 -> "章末余韵"
                    hasDialogue -> "人物对白"
                    else -> "叙事铺陈"
                }

                shots.add(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = projectId,
                        shotIndex = sIdx + 1,
                        scale = scale,
                        characterIds = charIds,
                        visualPrompt = "$visualBasis，出镜人物：$actorLabel，场景：${boundScene.name}（${boundScene.lightingStyle}），${panelFraming(aspect, visualStyle)}",
                        dialogue = extractedDialogue,
                        emotionMood = mood,
                                providerId = defaultProviderId,
                        status = ShotStatus.DRAFT,
                        sceneId = boundScene.id,
                        narration = preservedNarration
                    )
                )
            }
        }
        return ScriptGenerationOutput(
            episodes = episodes,
            shots = shots,
            usedRemoteLlm = false,
            note = note,
            characters = generatedCharacters,
            scenes = generatedScenes
        )
    }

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
    ): List<FidelityDialoguePatch> {
        require(project.id == episode.projectId && existingShots.all {
            it.episodeId == episode.id && it.projectId == project.id
        }) { "原著对白修复章节归属不一致" }
        val orderedShots = existingShots.sortedBy { it.shotIndex }
        val requested = missingDialogues.map { it.trim() }.toSet()
        val checks = NovelFidelityChecker.checkDialogues(
            episode.sourceNovelText.ifBlank { episode.synopsis }, orderedShots, characters
        )
        val candidates = checks.filter {
            it.text in requested &&
                (it.status == DialogueStatus.MISSING || it.status == DialogueStatus.NARRATED)
        }
        val cleanMissing = candidates.map { it.text }
        if (cleanMissing.isEmpty() || orderedShots.isEmpty()) return emptyList()
        fun validated(patches: List<FidelityDialoguePatch>) = sanitizeFidelityPatches(
            patches, orderedShots, characters, lockedShotIds, candidates, episode.id
        )
        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return validated(buildDeterministicFidelityPatches(
                episode = episode,
                orderedShots = orderedShots,
                missingDialogues = cleanMissing,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds
            ))
        }

        return try {
            val endpoint = scriptEndpoint(config)

            val charNameById = characters.associate { it.id to it.name.trim() }
            val sceneNameById = scenes.associate { it.id to it.name.trim() }
            val compactShotTable = if (orderedShots.isEmpty()) {
                "（当前章节暂无分镜，请使用 INSERT_AFTER 且 targetShotId 置空）"
            } else {
                orderedShots.joinToString("\n") { shot ->
                    val lockTag = if (shot.id in lockedShotIds) "LOCKED" else "UNLOCKED"
                    val charNames = shot.characterIds.mapNotNull { charNameById[it] }.joinToString("、").ifBlank { "-" }
                    val sceneName = sceneNameById[shot.sceneId].orEmpty().ifBlank { "-" }
                    val dlgSnippet = shot.dialogue.replace("\n", " ").trim().take(40).ifBlank { "(空)" }
                    val visSnippet = shot.visualPrompt.replace("\n", " ").trim().take(48)
                    "${shot.id} | #${shot.shotIndex} | [$lockTag] | ${shot.scale.name} | 角色:$charNames | 场景:$sceneName | 对白:$dlgSnippet | 画面:$visSnippet"
                }
            }
            val charCatalog = characters.joinToString("；") { "${it.id}:${it.name}(${it.roleTag})" }
                .ifBlank { "（无预置角色）" }
            val missingBlock = candidates.map { "sourceStart=${it.start}：[${it.start},${it.endExclusive}) ${it.text}" }.joinToString("\n")
            val sourceNovelBlock = buildLocalDialogueContextWindows(
                sourceText = episode.sourceNovelText.trim(),
                missingDialogues = cleanMissing,
                radius = 400
            )

            val systemPrompt = """
                你是长篇小说漫画分镜忠实度修复编剧。
                任务：对照本章原著小说正文，将漏掉的原著关键对白（missingDialogues）按原著叙事先后顺序、以最小改动补齐到现有分镜表中。
                规则：
                1. 只能输出两种 action：`UPDATE_SHOT`（修改未锁定分镜的对白）或 `INSERT_AFTER`（在对应原著时间位置的前置分镜后插入新分镜）。
                2. 严禁对标记为 [LOCKED] 的分镜使用 `UPDATE_SHOT`（可在其后使用 `INSERT_AFTER`）。
                3. 仅选择原著缺句位置和目标分镜。不得生成对白、旁白或其他创作字段。
                4. 仅返回严格 JSON，格式如下：
                {
                  "patches": [
                    {
                      "action": "UPDATE_SHOT|INSERT_AFTER",
                      "targetShotId": "shot_xxx",
                      "episodeId": "${episode.id}",
                      "sourceStart": 123
                    }
                  ]
                }
            """.trimIndent()

            val userPrompt = """
                项目：《${project.title}》（${project.genre.label}）
                章节：第${episode.episodeNumber}章 ${episode.title}
                角色表：$charCatalog
                本章原著小说正文：
                $sourceNovelBlock

                现有分镜索引表：
                $compactShotTable

                缺失的原著对白列表（请按原著顺序全部补齐）：
                $missingBlock
            """.trimIndent()

            val body = scriptRequestBody(config, config.temperature.toDouble().coerceIn(0.1, 0.5)) {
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

            val resp = postScriptRequest(budgetGate, config, endpoint, body, "原著对白忠实度修复")
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "忠实度对白修复返回非 JSON 响应", resp.body)
            val rawContent = extractScriptResponseText(respJson, scriptProtocolFor(config))
            val extracted = extractJsonPayloadWithStatus(rawContent)
            if (extracted.wasTruncatedRepaired) {
                logger.warning("repairMissingFidelityDialogues: LLM JSON output was truncated and repaired")
            }
            val payload = extracted.json
            if (payload.isBlank() || extracted.wasTruncatedRepaired) return emptyList()

            val parsedPatches = runCatching {
                if (payload.trimStart().startsWith("[")) {
                    lenientJson.decodeFromString<List<FidelityDialoguePatch>>(payload)
                } else {
                    lenientJson.decodeFromString<FidelityDialoguePatchEnvelope>(payload).patches
                }
            }.getOrNull().orEmpty()

            validated(parsedPatches.filter {
                (it.episodeId.isNullOrBlank() || it.episodeId == episode.id) && it.sourceStart != null
            }.map {
                it.copy(
                    episodeId = it.episodeId?.trim()?.takeIf { ep -> ep.isNotEmpty() } ?: episode.id,
                    visualPrompt = "",
                    characterIds = emptyList()
                )
            })
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            if (err.isFatalProviderAuthFailure()) throw err
            emptyList()
        }
    }

    fun sanitizeFidelityPatches(
        rawPatches: List<FidelityDialoguePatch>,
        orderedShots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        lockedShotIds: Set<String>,
        candidates: List<DialogueCheck>,
        episodeId: String
    ): List<FidelityDialoguePatch> {
        val validShotIds = orderedShots.filter { it.episodeId == episodeId }.mapTo(hashSetOf()) { it.id }
        val validCharIds = characters.mapTo(hashSetOf()) { it.id }
        val used = hashSetOf<Int>()
        return rawPatches.mapNotNull { patch ->
            val action = patch.action.trim().uppercase()
            if (action != "UPDATE_SHOT" && action != "INSERT_AFTER") return@mapNotNull null
            val resolvedEpisodeId = patch.episodeId?.trim()?.takeIf { it.isNotEmpty() } ?: episodeId
            if (patch.targetShotId !in validShotIds ||
                (action == "UPDATE_SHOT" && patch.targetShotId in lockedShotIds) ||
                resolvedEpisodeId != episodeId ||
                patch.narration.isNotBlank() || !validCharIds.containsAll(patch.characterIds)
            ) return@mapNotNull null
            val line = patch.dialogue.trim()
            val candidate = if (patch.sourceStart != null) {
                candidates.singleOrNull { item ->
                    item.start == patch.sourceStart &&
                        (line.isEmpty() || line == item.text ||
                            line == "「${item.text}」" || line == "“${item.text}”" || line == "\"${item.text}\"")
                }
            } else {
                candidates.firstOrNull { item ->
                    item.start !in used &&
                        (line == item.text ||
                            line == "「${item.text}」" || line == "“${item.text}”" || line == "\"${item.text}\"")
                }
            } ?: return@mapNotNull null
            if (!used.add(candidate.start)) return@mapNotNull null
            patch.copy(action = action, dialogue = "「${candidate.text}」", sourceStart = candidate.start,
                episodeId = episodeId, characterIds = listOfNotNull(candidate.speakerId).ifEmpty { patch.characterIds })
        }.sortedBy { it.sourceStart }
    }

    fun buildDeterministicFidelityPatches(
        episode: Episode,
        orderedShots: List<StoryboardShot>,
        missingDialogues: List<String>,
        characters: List<CharacterAsset>,
        scenes: List<SceneAsset>,
        lockedShotIds: Set<String>
    ): List<FidelityDialoguePatch> {
        val unlockedShots = orderedShots.filter { it.id !in lockedShotIds }
        val emptyDialogueUnlocked = unlockedShots
            .filter { it.dialogue.isBlank() }
            .toMutableList()
        val defaultAnchorShot = unlockedShots.lastOrNull() ?: orderedShots.lastOrNull()
        val sourceText = episode.sourceNovelText.ifBlank { episode.synopsis }

        // Map each existing shot to its chronological offset in sourceText (when discoverable)
        val shotOffsets = orderedShots.map { shot ->
            shot to locateShotOffsetInSource(shot, sourceText)
        }
        val shotOffsetById = shotOffsets.associate { it.first.id to it.second }

        // Order missing dialogues chronologically according to their appearance in sourceText
        val chronologicallyOrderedMissing = missingDialogues
            .mapIndexed { originalIdx, line ->
                val clean = line.trim()
                val offset = locateDialogueOffsetInSource(clean, sourceText)
                Triple(clean, offset, originalIdx)
            }
            .filter { it.first.isNotEmpty() }
            .sortedWith(
                compareBy<Triple<String, Int, Int>> { if (it.second >= 0) 0 else 1 }
                    .thenBy { it.second }
                    .thenBy { it.third }
            )

        val patches = mutableListOf<FidelityDialoguePatch>()
        for ((cleanLine, lineOffset, _) in chronologicallyOrderedMissing) {
            val formattedDialogue = if (
                cleanLine.startsWith("「") || cleanLine.startsWith("“") || cleanLine.startsWith("\"")
            ) {
                cleanLine
            } else {
                "「$cleanLine」"
            }

            val inferredCharIds = inferCharactersForDialogue(
                dialogue = cleanLine,
                sourceNovelText = sourceText,
                characters = characters
            )

            val chronologicalAnchor = if (lineOffset >= 0) {
                shotOffsets
                    .filter { it.second in 0..lineOffset }
                    .maxByOrNull { it.second }
                    ?.first
            } else {
                null
            } ?: defaultAnchorShot

            val reusableShot = pickChronologicallyAlignedEmptyShot(
                emptyDialogueUnlocked = emptyDialogueUnlocked,
                lineOffset = lineOffset,
                inferredCharIds = inferredCharIds,
                chronologicalAnchor = chronologicalAnchor,
                shotOffsets = shotOffsets,
                shotOffsetById = shotOffsetById
            )
            if (reusableShot != null) {
                val mergedChars = (reusableShot.characterIds + inferredCharIds).distinct()
                patches.add(
                    FidelityDialoguePatch(
                        action = "UPDATE_SHOT",
                        targetShotId = reusableShot.id,
                        dialogue = formattedDialogue,
                        visualPrompt = "",
                        narration = "",
                        characterIds = mergedChars
                    )
                )
            } else {

                val anchorId = chronologicalAnchor?.id.orEmpty()
                val anchorSceneName = chronologicalAnchor?.sceneId
                    ?.takeIf { it.isNotBlank() }
                    ?.let { sid -> scenes.firstOrNull { it.id == sid }?.name }
                    ?: scenes.firstOrNull()?.name.orEmpty()
                val speakerNames = inferredCharIds
                    .mapNotNull { cid -> characters.firstOrNull { it.id == cid }?.name?.trim() }
                    .joinToString("、")
                val visualParts = buildList {
                    add(if (speakerNames.isNotEmpty()) "${speakerNames}情绪特写镜头，神情凝重说出关键台词" else "人物情绪特写镜头，目光锐利说出关键台词")
                    if (anchorSceneName.isNotEmpty()) {
                        add("场景：$anchorSceneName")
                    }
                    add("延续相邻分格的光影与视线方向")
                }
                val resolvedChars = inferredCharIds.ifEmpty {
                    chronologicalAnchor?.characterIds.orEmpty()
                }
                patches.add(
                    FidelityDialoguePatch(
                        action = "INSERT_AFTER",
                        targetShotId = anchorId,
                        dialogue = formattedDialogue,
                        visualPrompt = visualParts.joinToString("，"),
                        narration = "",
                        characterIds = resolvedChars
                    )
                )
            }
        }
        return patches
    }

    private fun buildLocalDialogueContextWindows(
        sourceText: String,
        missingDialogues: List<String>,
        radius: Int = 400
    ): String {
        if (sourceText.isBlank()) return "（未提供本章原文）"
        if (sourceText.length <= 2_400) return sourceText

        val ranges = mutableListOf<IntRange>()
        for (line in missingDialogues) {
            val offset = locateDialogueOffsetInSource(line, sourceText)
            if (offset >= 0) {
                val start = (offset - radius).coerceAtLeast(0)
                val end = (offset + line.length + radius).coerceAtMost(sourceText.length)
                ranges.add(start..end)
            }
        }
        if (ranges.isEmpty()) {
            val head = sourceText.take(1_200)
            val tail = sourceText.takeLast(1_200)
            return "$head\n……（中间略）……\n$tail"
        }

        val sortedRanges = ranges.sortedBy { it.first }
        val merged = mutableListOf<IntRange>()
        for (r in sortedRanges) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 80) {
                merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
            } else {
                merged.add(r)
            }
        }

        val result = StringBuilder()
        for ((idx, range) in merged.withIndex()) {
            if (result.length >= MAX_REMOTE_NOVEL_CHARS) break
            if (idx > 0) result.append("\n……\n")
            val prefix = if (range.first > 0) "……" else ""
            val suffix = if (range.last < sourceText.length) "……" else ""
            result.append("【原文片段${idx + 1}（字位 ${range.first}-${range.last}）】\n")
            result.append(prefix)
            result.append(sourceText.substring(range.first, range.last))
            result.append(suffix)
        }
        return result.toString().take(MAX_REMOTE_NOVEL_CHARS)
    }

    private fun pickChronologicallyAlignedEmptyShot(
        emptyDialogueUnlocked: MutableList<StoryboardShot>,
        lineOffset: Int,
        inferredCharIds: List<String>,
        chronologicalAnchor: StoryboardShot?,
        shotOffsets: List<Pair<StoryboardShot, Int>>,
        shotOffsetById: Map<String, Int>
    ): StoryboardShot? {
        if (emptyDialogueUnlocked.isEmpty()) return null
        if (lineOffset < 0) return emptyDialogueUnlocked.removeFirstOrNull()

        var bestAnchoredIdx = -1
        var bestAnchoredDist = Int.MAX_VALUE
        for (i in emptyDialogueUnlocked.indices) {
            val candidate = emptyDialogueUnlocked[i]
            val candidateOffset = shotOffsetById[candidate.id] ?: -1
            if (candidateOffset < 0) continue
            val dist = kotlin.math.abs(candidateOffset - lineOffset)
            if (dist > 350) continue
            val lo = minOf(candidateOffset, lineOffset)
            val hi = maxOf(candidateOffset, lineOffset)
            val separatedByAnotherShot = shotOffsets.any { (other, otherOffset) ->
                other.id != candidate.id && otherOffset in (lo + 1) until hi
            }
            if (!separatedByAnotherShot && dist < bestAnchoredDist) {
                bestAnchoredDist = dist
                bestAnchoredIdx = i
            }
        }
        if (bestAnchoredIdx >= 0) {
            return emptyDialogueUnlocked.removeAt(bestAnchoredIdx)
        }

        val unanchoredIdx = emptyDialogueUnlocked.indexOfFirst { candidate ->
            val candidateOffset = shotOffsetById[candidate.id] ?: -1
            if (candidateOffset >= 0) {
                false
            } else {
                val sharesSpeaker = inferredCharIds.isNotEmpty() &&
                    candidate.characterIds.any { it in inferredCharIds }
                val indexAligned = chronologicalAnchor == null ||
                    candidate.shotIndex >= chronologicalAnchor.shotIndex
                sharesSpeaker || indexAligned
            }
        }
        return if (unanchoredIdx >= 0) emptyDialogueUnlocked.removeAt(unanchoredIdx) else null
    }

    private fun locateDialogueOffsetInSource(dialogue: String, sourceText: String): Int {
        if (dialogue.isBlank() || sourceText.isBlank()) return -1
        val stripped = dialogue.trim().trim('「', '」', '“', '”', '『', '』', '"')
        if (stripped.isEmpty()) return -1
        val exact = sourceText.indexOf(stripped)
        if (exact >= 0) return exact
        if (stripped.length >= 6) {
            return sourceText.indexOf(stripped.take(8))
        }
        return -1
    }

    private fun locateShotOffsetInSource(shot: StoryboardShot, sourceText: String): Int {
        if (sourceText.isBlank()) return -1
        val candidates = listOf(shot.dialogue, shot.narration)
            .map { it.trim().trim('「', '」', '“', '”', '『', '』', '"') }
            .filter { it.length >= 4 }
        for (c in candidates) {
            val idx = sourceText.indexOf(c)
            if (idx >= 0) return idx
            val prefix = c.take(minOf(c.length, 10))
            val pIdx = sourceText.indexOf(prefix)
            if (pIdx >= 0) return pIdx
        }
        return -1
    }

    private fun inferCharactersForDialogue(
        dialogue: String,
        sourceNovelText: String,
        characters: List<CharacterAsset>
    ): List<String> {
        if (characters.isEmpty()) return emptyList()
        val matched = linkedSetOf<String>()
        val speakerContext = CharacterNameMatcher.stripQuotedSpokenBodies(dialogue)
        if (speakerContext.isNotBlank()) {
            matched.addAll(
                CharacterNameMatcher.matchCharacterIdsInText(
                    text = speakerContext,
                    characters = characters,
                    minLength = 1,
                    ignoreCase = false
                )
            )
        }
        if (sourceNovelText.isNotBlank() && dialogue.isNotBlank()) {
            val idx = sourceNovelText.indexOf(dialogue)
            if (idx >= 0) {
                val start = (idx - 24).coerceAtLeast(0)
                val end = (idx + dialogue.length + 24).coerceAtMost(sourceNovelText.length)
                val before = sourceNovelText.substring(start, idx)
                val after = sourceNovelText.substring(idx + dialogue.length, end)
                val surrounding = "$before\n$after"
                val beforeMatch = CharacterNameMatcher.findLastMatchedCharacter(before, characters, ignoreCase = false)
                if (beforeMatch != null) {
                    matched.add(beforeMatch.id)
                } else {
                    matched.addAll(
                        CharacterNameMatcher.matchCharacterIdsInText(
                            text = surrounding,
                            characters = characters,
                            minLength = 1,
                            ignoreCase = false
                        )
                    )
                }
            }
        }
        return matched.toList()
    }

    companion object {
        private const val PANEL_RULES = "遵循项目画幅与视觉风格，每格定格一个动作或表情，保持视线方向和前后空间一致。用 WS 建立环境，MS/OTS 交代人物关系，CU/ECU 突出情绪。"
        private val logger: Logger = Logger.getLogger(LlmScriptGenerator::class.java.name)
        private const val NOVEL_ADAPTATION_MIN_LENGTH = 120
        private const val MAX_REMOTE_NOVEL_CHARS = 24_000
        private const val MAX_STORY_BIBLE_SAMPLE_CHARS = 14_000
        private const val DEFAULT_LLM_MAX_TOKENS = 8_192
        private const val MAX_STORY_MEMORY_CHARS = 1_600
        private const val MAX_CHUNK_HANDOFF_TAIL_CHARS = 350
        private const val MAX_EPISODES_PER_REQUEST = 120
        private const val MAX_SHOTS_PER_CHAPTER = 120
        private val CHARACTER_NAME_DELIMITER_REGEX = Regex("""[,，、/|+&;；\s()（）\[\]【】]+""")
        private val STORY_BIBLE_QUOTE_STRIP_REGEX = Regex("""[\s“”"'‘’「」『』，,。！？!?；;：:、…—\-·•・()]+""")
        private val STORY_BIBLE_INVALID_NAMES = setOf(
            "未提及", "无", "暂无", "未知", "主角", "配角", "龙套", "路人", "旁白", "画外音", "人物"
        )
        private val LOCAL_BIBLE_STOPWORDS = setOf(
            "忽然", "突然", "顿时", "此时", "此刻", "片刻", "众人", "所有人", "人们", "大家",
            "声音", "目光", "脸色", "嘴角", "眉头", "眼神", "脚步", "身影", "话音", "空气"
        )
        private val SPEAKER_PREFIX_STOPWORDS = setOf(
            "只见", "随即", "接着", "然后", "一边", "连忙", "急忙", "立刻", "马上", "不禁",
            "不由", "缓缓", "轻轻", "冷冷", "淡淡", "低声", "沉声", "轻声", "怒声", "笑着",
            "说着", "问道", "答道", "回道", "开口", "闻言", "见状", "于是", "可是", "但是"
        )
        private val SPEAKER_ATTRIBUTION_BEFORE_QUOTE_REGEX = Regex(
            """([\u4e00-\u9fa5]{2,4})(?:[\u4e00-\u9fa5]{0,4}(?:道|说|问|喊|喝|叹|答|回|笑|怒|惊|叫|唤|嘱咐|开口|冷笑|轻叹|喃喃|自语))?[:：]?$"""
        )
        private const val MAX_SHOTS_PER_CHUNK = 15
        private const val MAX_TAIL_CONTINUATION_ROUNDS = 3
        private const val SCRIPT_MAX_RETRIES = 2
        private const val SCRIPT_BASE_BACKOFF_MS = 800L
        private const val SCRIPT_MAX_BACKOFF_MS = 20_000L
        private val FATAL_PROVIDER_AUTH_CODES = setOf(401, 402, 403)
        internal const val LONG_CHAPTER_CHUNK_THRESHOLD = 2000
        internal const val DEFAULT_LONG_CHAPTER_CHUNK_CHARS = 1900
        private val DEFAULT_CHARACTER_COLORS = listOf(
            0xFFFFB800L,
            0xFFEC4899L,
            0xFF06B6D4L,
            0xFF8B5CF6L,
            0xFFEA580CL
        )
    }
}
