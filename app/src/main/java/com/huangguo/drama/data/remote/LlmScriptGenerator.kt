package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.SceneAsset
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.VideoAspectRatio
import kotlinx.coroutines.CancellationException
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
import java.util.UUID
import kotlin.math.round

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
    val voiceStyle: String = "磁性低沉青年音",
    val voiceId: String = ""
)

@Serializable
data class GeneratedSceneItem(
    val name: String,
    val environmentPrompt: String = "",
    val lightingStyle: String = "霓虹冷青与暖金强对比"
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
    val camera: String = "PUSH_IN",
    val characterName: String = "",
    val sceneName: String = "",
    val visualPrompt: String = "",
    val dialogue: String = "",
    val narration: String = "",
    val emotionMood: String = "强反转",
    @Serializable(with = FlexibleIntSerializer::class)
    val durationSeconds: Int = 5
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
    val dialogue: String,
    val visualPrompt: String = "",
    val narration: String = "",
    val characterIds: List<String> = emptyList()
)

@Serializable
private data class FidelityDialoguePatchEnvelope(
    val patches: List<FidelityDialoguePatch> = emptyList()
)

class LlmScriptGenerator(
    private val support: HttpAdapterSupport
) {
    var defaultBudgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null

    private fun estimateLlmCallCostCny(payloadChars: Int): Double =
        ((payloadChars.coerceAtLeast(0) / 1000.0) * 0.015).coerceAtLeast(0.02)
    @OptIn(ExperimentalSerializationApi::class)
    internal val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        allowTrailingComma = true
        explicitNulls = false
    }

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
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): ScriptGenerationOutput {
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
                note = "未配置编剧大模型 Key，已使用黄果爽剧节拍引擎本地生成结构化分镜"
            )
        }

        return try {
            val base = support.normalizeBaseUrl(llmConfig.baseUrl)
            val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
                base
            } else {
                "$base/chat/completions"
            }
            val isNovelAdaptationMode = premise.length >= NOVEL_ADAPTATION_MIN_LENGTH
            val charSummary = if (characters.isEmpty()) {
                "请从创意/原文中自动提取核心主角与关键对手角色"
            } else {
                characters.joinToString("；") { "${it.name}(${it.roleTag}): ${it.appearancePrompt}" }
            }

            val adaptationRuleBlock = if (isNovelAdaptationMode) {
                """
                【网文章节改编模式已启用】
                - 必须提炼并保留原著中的核心冲突对话与高能反转金句，禁止平铺直叙的流水账总结。
                - 自动从原著中拆解提取完整角色库（characters）与核心场景库（scenes），并确保每个分镜绑定准确的 characterName 与 sceneName。
                """.trimIndent()
            } else {
                """
                【一句话创意扩写模式】
                - 自动补全立体主角/反派角色设定（characters）与高辨识度核心场景（scenes），每个分镜绑定对应的 characterName 与 sceneName。
                """.trimIndent()
            }

            val liveActionShotRuleBlock = if (genre != DramaGenre.AI_COMIC) {
                """
                【真人影视级正反打机位与微表情规范】
                - 双人冲突或对话分镜必须采用真人短剧正反打机位节奏：MS/OTS（过肩建立关系）-> 反打 CU（特写承接台词压迫）-> 情绪微表情 ECU（大特写捕捉情绪爆发），严禁越轴跳切；
                - 强化真实肢体动作与微表情细节描写（如眼神闪躲、指节发白、甩手、推门、喉结滚动、指尖轻叩桌面），杜绝空洞形容词或塑料摆拍感。
                """.trimIndent()
            } else {
                ""
            }

            val systemPrompt = """
                你是一位精通中国竖屏微短剧（红果/黄果短剧工业化工作流）的金牌导演与AI分镜编剧。
                核心节拍要求：
                1. 黄金 3 秒强冲突钩子开场，第 1 镜即引爆视觉与情绪冲击；
                2. 每镜具备清晰情绪张力推进，镜头景别与运镜交替服务爽点节奏；
                3. 每集末尾必须设置强悬念卡点断章（hookEnding），勾住观众追更下一集。
                $liveActionShotRuleBlock
                $adaptationRuleBlock
                必须严格只返回纯 JSON，格式如下：
                {
                  "characters": [
                    {
                      "name": "角色名",
                      "roleTag": "男主|女主|反派|配角",
                      "appearancePrompt": "角色外貌与年龄气质锚点描述",
                      "wardrobePrompt": "标志性定妆服装与配饰",
                      "voiceStyle": "磁性低沉青年音",
                      "voiceId": "zh_male_calm|zh_male_boss|zh_female_cold|zh_female_sweet"
                    }
                  ],
                  "scenes": [
                    {
                      "name": "场景名",
                      "environmentPrompt": "9:16竖屏空间环境与美术陈设细节",
                      "lightingStyle": "光影色彩与氛围风格"
                    }
                  ],
                  "episodes": [
                    {
                      "episodeNumber": 1,
                      "title": "第1集：...",
                      "synopsis": "...",
                      "hookEnding": "...",
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "camera": "PUSH_IN|PULL_OUT|ORBIT|FOLLOW|PAN_UP|FIXED",
                          "characterName": "角色名",
                          "sceneName": "对应 scenes 中的场景名",
                          "visualPrompt": "用于视频生成模型的详细中文画面描述（含光影、构图、人物动作）",
                          "dialogue": "「短剧台词」",
                          "emotionMood": "情绪标签",
                          "durationSeconds": 5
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
                "网文/小说章节原文（请按网文章节改编模式拆解，保留原著核心冲突对话）：\n$premise"
            } else {
                "核心创意/梗概：$premise"
            }
            val safeEpisodeCount = episodeCount.coerceIn(1, 6)
            val safeShotsPerEpisode = shotsPerEpisode.coerceIn(1, 12)
            val userPrompt = """
                剧名：《$title》
                题材：${genre.label}
                $premiseSection
                已有角色参考：$charSummary
                ${memoryBlock}请提取角色库与场景库，并生成 $safeEpisodeCount 集，每集 $safeShotsPerEpisode 个连续镜头分镜（每个镜头务必填写 sceneName 与 characterName）。
            """.trimIndent()

            val body = buildJsonObject {
                put("model", llmConfig.modelName.ifBlank { "deepseek-chat" })
                put("temperature", llmConfig.temperature.toDouble())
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

            (budgetGate ?: defaultBudgetGate)?.invoke(
                estimateLlmCallCostCny(body.length),
                "编剧脚本生成(${llmConfig.modelName.ifBlank { "deepseek-chat" }})"
            )
            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${llmConfig.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "LLM 返回非 JSON 对象响应", resp.body)
            val content = JsonPathExtractor.firstNonBlank(
                respJson,
                "choices[0].message.content",
                "output.text"
            )
            if (content.isBlank()) {
                throw AdapterException(resp.code, "LLM 返回空文本内容", resp.body)
            }
            val cleanedJson = extractJsonPayload(content)
            val bundle = lenientJson.decodeFromString<GeneratedStoryboardBundle>(cleanedJson)
            val validEpisodes = bundle.episodes.filter { it.shots.isNotEmpty() }
            if (validEpisodes.isEmpty()) {
                throw AdapterException(resp.code, "LLM 返回空分镜列表", resp.body)
            }
            mapBundleToDomain(
                projectId = projectId,
                existingCharacters = characters,
                defaultProviderId = defaultProviderId,
                bundle = bundle.copy(episodes = validEpisodes),
                usedRemote = true,
                note = "已通过 ${llmConfig.modelName} 生成 ${validEpisodes.size} 集 AI 分镜"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            buildStructuredOfflineScript(
                projectId = projectId,
                title = title,
                genre = genre,
                premise = premise,
                characters = characters,
                episodeCount = episodeCount,
                shotsPerEpisode = shotsPerEpisode,
                defaultProviderId = defaultProviderId,
                note = "远程LLM调用回退(${err.message?.take(60)})，已切换本地爽剧节拍引擎生成分镜"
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
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): GeneratedScriptResult {
        val nextEpisodeNumber = (previousEpisodes.maxOfOrNull { it.episodeNumber } ?: 0).coerceAtLeast(0) + 1
        val sortedPrev = previousEpisodes.sortedBy { it.episodeNumber }
        val latestEpisode = sortedPrev.lastOrNull()
        val latestMemorySummary = sortedPrev
            .mapNotNull { it.storyMemorySummary.trim().takeIf(String::isNotBlank) }
            .lastOrNull()
            .orEmpty()

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildOfflineEpisodeContinuation(
                project = project,
                nextEpisodeNumber = nextEpisodeNumber,
                latestEpisode = latestEpisode,
                previousMemorySummary = latestMemorySummary,
                characters = characters,
                scenes = scenes,
                previousLastShot = previousLastShot,
                note = "未配置编剧大模型 Key，已使用黄果连载续写引擎本地生成第${nextEpisodeNumber}集"
            )
        }

        return try {
            val base = support.normalizeBaseUrl(config.baseUrl)
            val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
                base
            } else {
                "$base/chat/completions"
            }

            val characterContext = if (characters.isEmpty()) {
                "暂无预设角色，请沿用剧名与题材自动补全"
            } else {
                characters.joinToString("\n") { char ->
                    val outfit = char.outfitState.trim().ifBlank { char.wardrobePrompt.trim() }
                    "- ${char.name}（${char.roleTag}）：外貌=${char.appearancePrompt}；当前造型状态(outfitState)=${outfit}"
                }
            }

            val sceneContext = if (scenes.isEmpty()) {
                "暂无预设场景，可结合剧情延续新建或复用场景"
            } else {
                scenes.joinToString("\n") { scene ->
                    "- ${scene.name}：${scene.environmentPrompt}（光影：${scene.lightingStyle}）"
                }
            }

            val prevHistoryBlock = if (sortedPrev.isEmpty()) {
                "当前为第1集开篇。"
            } else {
                sortedPrev.takeLast(3).joinToString("\n") { ep ->
                    "第${ep.episodeNumber}集《${ep.title}》：梗概=${ep.synopsis}；结尾卡点(hookEnding)=${ep.hookEnding}"
                }
            }

            val lastShotBlock = if (previousLastShot != null) {
                "上集末镜画面：${previousLastShot.visualPrompt}\n上集末镜台词：${previousLastShot.dialogue}"
            } else {
                "上集末镜：无具体分镜记录，请直接承接上集 hookEnding。"
            }

            val liveActionShotRuleBlock = if (project.genre != DramaGenre.AI_COMIC) {
                """
                【真人影视级正反打机位与微表情规范】
                - 双人冲突或对话分镜必须采用真人短剧正反打机位节奏：MS/OTS（过肩建立关系）-> 反打 CU（特写承接台词压迫）-> 情绪微表情 ECU（大特写捕捉情绪爆发），严禁越轴跳切；
                - 强化真实肢体动作与微表情细节描写（如眼神闪躲、指节发白、甩手、推门、喉结滚动），杜绝空洞形容词。
                """.trimIndent()
            } else {
                ""
            }

            val systemPrompt = """
                你是一位精通中国竖屏微短剧（红果/黄果短剧工业化连载工作流）的金牌导演与AI分镜编剧。
                当前任务：在已有连续剧上下文基础上，严格承接上一集结尾悬念（hookEnding）与末镜画面/台词，创作第 $nextEpisodeNumber 集的强节奏分镜脚本，并输出更新后的剧情记忆总结（storyMemorySummary）。
                核心要求：
                1. 第 1 镜必须在 3 秒内正面承接上集 hookEnding 的悬念冲突，不能断层或吃书；
                2. 保持角色外貌与当前 outfitState 造型连续性，优先复用已有角色与场景名称；
                3. 本集结尾同样设置新的强卡点悬念（hookEnding），并在 storyMemorySummary 中汇总截至第 $nextEpisodeNumber 集的最新人物关系、造型变化与未解伏笔。
                $liveActionShotRuleBlock
                必须严格只返回纯 JSON，格式如下：
                {
                  "storyMemorySummary": "截至第${nextEpisodeNumber}集结束的最新剧情记忆与伏笔追踪总结",
                  "characters": [
                    {
                      "name": "角色名",
                      "roleTag": "男主|女主|反派|配角",
                      "appearancePrompt": "角色外貌描述",
                      "wardrobePrompt": "服装描述",
                      "voiceStyle": "磁性低沉青年音",
                      "voiceId": "zh_male_calm|zh_male_boss|zh_female_cold|zh_female_sweet"
                    }
                  ],
                  "scenes": [
                    {
                      "name": "场景名",
                      "environmentPrompt": "9:16竖屏空间环境细节",
                      "lightingStyle": "光影氛围"
                    }
                  ],
                  "episodes": [
                    {
                      "episodeNumber": $nextEpisodeNumber,
                      "title": "第${nextEpisodeNumber}集：...",
                      "synopsis": "...",
                      "hookEnding": "...",
                      "storyMemorySummary": "本集更新后的剧情记忆总结",
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "camera": "PUSH_IN|PULL_OUT|ORBIT|FOLLOW|PAN_UP|FIXED",
                          "characterName": "角色名",
                          "sceneName": "场景名",
                          "visualPrompt": "详细中文画面描述",
                          "dialogue": "「短剧台词」",
                          "emotionMood": "情绪标签",
                          "durationSeconds": 5
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()

            val userPrompt = """
                剧名：《${project.title}》
                题材：${project.genre.label}
                核心梗概：${project.logline}
                待续写集号：第 $nextEpisodeNumber 集
                上集标题：${latestEpisode?.title.orEmpty()}
                上集梗概：${latestEpisode?.synopsis.orEmpty()}
                上集强卡点悬念(hookEnding)：${latestEpisode?.hookEnding.orEmpty()}
                累计剧情记忆(storyMemorySummary)：${latestMemorySummary.ifBlank { "无" }}
                近期剧集脉络：
                $prevHistoryBlock
                $lastShotBlock
                角色与当前造型状态(outfitState)：
                $characterContext
                已有场景库：
                $sceneContext
                请严格承接上集结尾悬念，输出第 $nextEpisodeNumber 集的 4 个高节奏分镜与更新后的 storyMemorySummary。
            """.trimIndent()

            val body = buildJsonObject {
                put("model", config.modelName.ifBlank { "deepseek-chat" })
                put("temperature", config.temperature.toDouble())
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

            (budgetGate ?: defaultBudgetGate)?.invoke(
                estimateLlmCallCostCny(body.length),
                "连载续写(${config.modelName.ifBlank { "deepseek-chat" }})"
            )
            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "LLM 续写返回非 JSON 对象响应", resp.body)
            val content = JsonPathExtractor.firstNonBlank(
                respJson,
                "choices[0].message.content",
                "output.text"
            )
            if (content.isBlank()) {
                throw AdapterException(resp.code, "LLM 续写返回空文本内容", resp.body)
            }
            val cleanedJson = extractJsonPayload(content)
            val bundle = lenientJson.decodeFromString<GeneratedStoryboardBundle>(cleanedJson)
            val targetEpItem = bundle.episodes.firstOrNull { it.shots.isNotEmpty() }
                ?: throw AdapterException(resp.code, "LLM 返回空续集分镜列表", resp.body)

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
                storyMemorySummary = updatedMemory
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
            buildOfflineEpisodeContinuation(
                project = project,
                nextEpisodeNumber = nextEpisodeNumber,
                latestEpisode = latestEpisode,
                previousMemorySummary = latestMemorySummary,
                characters = characters,
                scenes = scenes,
                previousLastShot = previousLastShot,
                note = "远程LLM续写回退(${err.message?.take(60)})，已切换本地连载引擎生成第${nextEpisodeNumber}集"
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
        val count = targetEpisodeCount.coerceIn(1, 10)

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildOfflineSplitEpisodes(
                project = project,
                novelText = trimmedNovel,
                count = count,
                characters = characters,
                scenes = scenes,
                note = "未配置编剧大模型 Key，已使用红果长文本本地拆集引擎拆分为 $count 集"
            )
        }

        return try {
            val base = support.normalizeBaseUrl(config.baseUrl)
            val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
                base
            } else {
                "$base/chat/completions"
            }

            val characterContext = if (characters.isEmpty()) {
                "暂无预设角色，请从原文自动提取核心主角、反派与关键配角"
            } else {
                characters.joinToString("\n") { char ->
                    "- ${char.name}（${char.roleTag}）：外貌=${char.appearancePrompt}；服装=${char.wardrobePrompt}"
                }
            }

            val sceneContext = if (scenes.isEmpty()) {
                "暂无预设场景，请从原文自动提炼高频核心场景"
            } else {
                scenes.joinToString("\n") { scene ->
                    "- ${scene.name}：${scene.environmentPrompt}（光影：${scene.lightingStyle}）"
                }
            }

            val liveActionShotRuleBlock = if (project.genre != DramaGenre.AI_COMIC) {
                """
                【真人影视级正反打机位与微表情规范】
                - 双人冲突或对话分镜必须采用真人短剧正反打机位节奏：MS/OTS（过肩建立关系）-> 反打 CU（特写承接台词压迫）-> 情绪微表情 ECU（大特写捕捉情绪爆发），严禁越轴跳切；
                - 强化真实肢体动作与微表情细节描写（如眼神闪躲、指节发白、甩手、推门、喉结滚动），杜绝空洞形容词。
                """.trimIndent()
            } else {
                ""
            }

            val systemPrompt = """
                你是一位精通中国竖屏微短剧（红果短剧 / Toonflow / waoowaoo 工业化长文本拆集工作流）的金牌总编剧与AI分镜导演。
                当前任务：将用户提供的小说长文/多场剧本，严格按照“黄金3秒开场钩子 -> 冲突升级正反打 -> 高潮反转卡点断章”的竖屏短剧结构，精准拆解为 $count 集连续短剧脚本。
                核心拆集原则：
                1. 严格按剧情高潮卡点将长文本拆分为 $count 集，每集独立成章又环环相扣，绝不允许流水账平铺直叙；
                2. 每集必须提炼核心冲突梗概（episodeSynopsis）、递进式爆款剧集标题（episodeTitle）与末尾强悬念断章钩子（hookEnding）；
                3. 每集生成 4~6 个 9:16 竖屏强节奏分镜（开场钩子特写、正反打对话、反转爆点），保留原著关键爽点台词；
                4. 为每集提取或复用核心角色（characters）与场景（scenes），确保每个分镜绑定准确的 characterName 与 sceneName。
                $liveActionShotRuleBlock
                必须严格只返回纯 JSON，格式如下：
                {
                  "episodes": [
                    {
                      "episodeNumber": 1,
                      "episodeTitle": "第1集：开局撕破脸",
                      "episodeSynopsis": "本集核心冲突梗概",
                      "hookEnding": "下集预告：强悬念卡点",
                      "characters": [
                        {
                          "name": "角色名",
                          "roleTag": "男主|女主|反派|配角",
                          "appearancePrompt": "外貌气质锚点",
                          "wardrobePrompt": "定妆服装",
                          "voiceStyle": "磁性低沉青年音",
                          "voiceId": "zh_male_calm|zh_male_boss|zh_female_cold|zh_female_sweet"
                        }
                      ],
                      "scenes": [
                        {
                          "name": "场景名",
                          "environmentPrompt": "9:16竖屏空间环境与陈设细节",
                          "lightingStyle": "光影氛围"
                        }
                      ],
                      "shots": [
                        {
                          "scale": "ECU|CU|MS|WS|OTS",
                          "camera": "PUSH_IN|PULL_OUT|ORBIT|FOLLOW|PAN_UP|FIXED",
                          "characterName": "角色名",
                          "sceneName": "场景名",
                          "visualPrompt": "用于视频生成模型的详细中文画面描述",
                          "dialogue": "「短剧台词」",
                          "emotionMood": "黄金钩子|高压对峙|反转爆点|卡点悬念",
                          "durationSeconds": 5
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()

            val remoteNovelPayload = if (trimmedNovel.length > MAX_REMOTE_NOVEL_CHARS) {
                val headLen = MAX_REMOTE_NOVEL_CHARS * 2 / 3
                val tailLen = MAX_REMOTE_NOVEL_CHARS - headLen
                "${trimmedNovel.take(headLen)}\n\n……（原文过长，已截取首尾高潮段落）……\n\n${trimmedNovel.takeLast(tailLen)}"
            } else {
                trimmedNovel
            }
            val userPrompt = """
                剧名：《${project.title}》
                题材：${project.genre.label}
                核心梗概：${project.logline}
                目标拆解集数：$count 集
                已有角色参考：
                $characterContext
                已有场景参考：
                $sceneContext
                小说/剧本正文（共 ${trimmedNovel.length} 字，请严格按高潮卡点拆分为 $count 集）：
                $remoteNovelPayload
            """.trimIndent()

            val body = buildJsonObject {
                put("model", config.modelName.ifBlank { "deepseek-chat" })
                put("temperature", config.temperature.toDouble())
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

            (budgetGate ?: defaultBudgetGate)?.invoke(
                estimateLlmCallCostCny(body.length),
                "长文本智能拆集(${config.modelName.ifBlank { "deepseek-chat" }})"
            )
            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "LLM 拆集返回非 JSON 对象响应", resp.body)
            val content = JsonPathExtractor.firstNonBlank(
                respJson,
                "choices[0].message.content",
                "output.text"
            )
            if (content.isBlank()) {
                throw AdapterException(resp.code, "LLM 拆集返回空文本内容", resp.body)
            }
            val splitBundle = parseSplitNovelBundle(content)
            val validEpisodes = splitBundle.episodes.filter { it.shots.isNotEmpty() }
            if (validEpisodes.isEmpty()) {
                throw AdapterException(resp.code, "LLM 返回空拆集结果", resp.body)
            }

            val targetEpisodes = validEpisodes.take(count)
            val results = mutableListOf<GeneratedScriptResult>()
            var accumulatedCharacters = characters
            var accumulatedScenes = scenes
            var runningMemory = splitBundle.storyMemorySummary.trim()

            targetEpisodes.forEachIndexed { idx, epItem ->
                val epNum = if (epItem.episodeNumber > 0) epItem.episodeNumber else idx + 1
                val epTitle = epItem.episodeTitle.trim()
                    .ifBlank { epItem.title.trim() }
                    .ifBlank { buildProgressiveSplitTitle(epNum, targetEpisodes.size) }
                val epSynopsis = epItem.episodeSynopsis.trim()
                    .ifBlank { epItem.synopsis.trim() }
                    .ifBlank { "第${epNum}集：高能冲突推进与反转铺垫" }
                val epHook = epItem.hookEnding.trim()
                    .ifBlank { "下集预告：关键底牌即将揭晓，危机骤然升级……" }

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
                    note = "已通过 ${config.modelName} 智能拆解为 ${targetEpisodes.size} 集短剧（第${epNum}集）"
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
                    storyMemorySummary = runningMemory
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
            buildOfflineSplitEpisodes(
                project = project,
                novelText = trimmedNovel,
                count = count,
                characters = characters,
                scenes = scenes,
                note = "远程LLM拆集回退(${err.message?.take(60)})，已切换本地红果长文本拆集引擎"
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
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): GeneratedScriptBundle {
        val trimmedChapter = chapterText.trim()
        if (trimmedChapter.isEmpty()) {
            throw IllegalArgumentException("章节原文不能为空")
        }
        val safeChapterNumber = chapterNumber.coerceAtLeast(1)
        val safeShotCount = targetShotCount.coerceIn(1, 20)
        val resolvedTitle = chapterTitle.trim().ifBlank { "第${safeChapterNumber}章" }

        if (trimmedChapter.length > LONG_CHAPTER_CHUNK_THRESHOLD) {
            val chunks = splitLongChapterIntoChunks(trimmedChapter, DEFAULT_LONG_CHAPTER_CHUNK_CHARS)
            if (chunks.size > 1) {
                return adaptLongChapterInChunks(
                    config = config,
                    project = project,
                    chapterNumber = safeChapterNumber,
                    chapterTitle = resolvedTitle,
                    fullChapterText = trimmedChapter,
                    chunks = chunks,
                    existingCharacters = existingCharacters,
                    existingScenes = existingScenes,
                    previousChapterSummary = previousChapterSummary,
                    targetShotCount = safeShotCount,
                    budgetGate = budgetGate
                )
            }
        }

        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = trimmedChapter,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = previousChapterSummary,
                targetShotCount = safeShotCount,
                note = "未配置编剧大模型 Key，已使用原著忠实本地拆解引擎生成第${safeChapterNumber}章分镜"
            )
        }

        return try {
            adaptSingleChapterChunkRemote(
                config = config,
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = trimmedChapter,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = previousChapterSummary,
                targetShotCount = safeShotCount,
                budgetGate = budgetGate
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (err: Exception) {
            buildFaithfulOfflineChapterBundle(
                project = project,
                chapterNumber = safeChapterNumber,
                chapterTitle = resolvedTitle,
                chapterText = trimmedChapter,
                existingCharacters = existingCharacters,
                existingScenes = existingScenes,
                previousChapterSummary = previousChapterSummary,
                targetShotCount = safeShotCount,
                note = "远程LLM原著改编回退(${err.message?.take(60)})，已切换原著忠实本地拆解引擎"
            )
        }
    }

    internal fun splitLongChapterIntoChunks(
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
        targetShotCount: Int,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): GeneratedScriptBundle {
        val perChunkShotCount = ((targetShotCount + chunks.size - 1) / chunks.size).coerceIn(2, 12)
        val hasRemoteConfig = config.apiKey.isNotBlank() && config.baseUrl.isNotBlank()

        val mergedShots = mutableListOf<StoryboardShot>()
        val accumulatedCharacters = existingCharacters.toMutableList()
        val accumulatedScenes = existingScenes.toMutableList()
        val newlyDiscoveredCharacters = mutableListOf<CharacterAsset>()
        val newlyDiscoveredScenes = mutableListOf<SceneAsset>()

        var anyRemoteUsed = false
        var fallbackCount = 0
        var lastTailSummary = ""
        var resolvedTitle = chapterTitle
        var resolvedHookEnding = ""
        val chunkSynopses = mutableListOf<String>()

        chunks.forEachIndexed { idx, chunkText ->
            val chunkContext = buildString {
                if (previousChapterSummary.isNotBlank()) {
                    append(previousChapterSummary.trim())
                }
                if (lastTailSummary.isNotBlank()) {
                    if (isNotEmpty()) append("\n")
                    append("【上段末句承接摘要（第${idx}/${chunks.size}段）】")
                    append(lastTailSummary)
                }
            }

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
                        note = "第${idx + 1}/${chunks.size}段远程回退(${err.message?.take(40)})，已切换本地分段拆解"
                    )
                }
            }

            chunkBundle.characters.forEach { ch ->
                val exists = accumulatedCharacters.any {
                    it.id == ch.id || (it.name.isNotBlank() && it.name.equals(ch.name, ignoreCase = true))
                }
                if (!exists) {
                    accumulatedCharacters.add(ch)
                    newlyDiscoveredCharacters.add(ch)
                }
            }
            chunkBundle.scenes.forEach { sc ->
                val exists = accumulatedScenes.any {
                    it.id == sc.id || (it.name.isNotBlank() && it.name.equals(sc.name, ignoreCase = true))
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

        val mergedSynopsis = buildObjectiveChapterSynopsis(fullChapterText)
            .ifBlank { chunkSynopses.firstOrNull().orEmpty() }
        val updatedMemory = buildFaithfulMemorySummary(
            previousSummary = previousChapterSummary,
            chapterNumber = chapterNumber,
            chapterTitle = resolvedTitle,
            synopsis = mergedSynopsis
        )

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
        val sentences = Regex("[^。！？；.!?\n]+[。！？；.!?\n]?")
            .findAll(chunkText.trim())
            .map { it.value.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val tailSentence = sentences.lastOrNull() ?: chunkText.trim().takeLast(100)
        val compactTail = if (tailSentence.length > 100) "${tailSentence.take(100)}…" else tailSentence
        val lastShotHint = chunkShots.lastOrNull()?.visualPrompt?.trim()?.take(60).orEmpty()
        return if (lastShotHint.isNotBlank()) {
            "上段末句：$compactTail；上段末镜：$lastShotHint"
        } else {
            "上段末句：$compactTail"
        }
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
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): GeneratedScriptBundle {
        val base = support.normalizeBaseUrl(config.baseUrl)
        val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
            base
        } else {
            "$base/chat/completions"
        }

        val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)
        val characterContext = if (existingCharacters.isEmpty()) {
            "暂无已有角色，请严格依据原著正文提取本章出场的真实人物，严禁杜撰不存在的角色"
        } else {
            existingCharacters.joinToString("\n") { char ->
                val outfit = char.outfitState.trim().ifBlank { char.wardrobePrompt.trim() }
                "- ${char.name}（${char.roleTag}）：外貌=${char.appearancePrompt}；服装/造型=${outfit}"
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
            你是一位专注于长篇小说真人电影级影视化改编的总编剧与实拍分镜导演。
            当前任务：将用户提供的原著小说章节逐段拆解为约 $targetShotCount 个电影级真人实拍分镜（画幅：${aspect.displayName} ${aspect.ratio}）。
            必须严格遵守以下原著忠实改编铁律：
            1. 严格忠实原著剧情、人物性格、时代氛围与叙事节奏，严禁魔改、严禁杜撰原著不存在的剧情反转，严禁加入“爽剧3秒钩子 / 打脸反转 / 霸总套话 / 卡点断章”等微短剧套话；
            2. 逐段拆解原著内容，清晰拆分每个分镜的五要素：
               - narration（电影旁白）：忠实保留原著中的叙事描写、心理活动、环境铺垫与时间过渡；纯对话镜头可留空字符串 ""；
               - dialogue（原著人物对白）：严格保留原著引号内的人物真实台词，无对话的叙事或空镜镜头必须留空字符串 ""；
               - visualPrompt（真人写实电影画面）：用 35mm 真人电影实拍镜头语言描写人物动作、神态微表情、环境空间与自然光影，严禁出现低质网剧套话；
               - scale（景别：ECU|CU|MS|WS|OTS）与 camera（运镜：PUSH_IN|PULL_OUT|ORBIT|FOLLOW|PAN_UP|FIXED）；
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
                  "appearancePrompt": "符合原著描写的真人写实外貌与气质锚点",
                  "wardrobePrompt": "符合时代背景与原著描写的服装造型",
                  "voiceStyle": "契合人物性格的真实人声风格",
                  "voiceId": "zh_male_calm|zh_male_boss|zh_female_cold|zh_female_sweet"
                }
              ],
              "scenes": [
                {
                  "name": "原著场景名",
                  "environmentPrompt": "${aspect.ratio}电影宽屏实景空间与美术陈设细节",
                  "lightingStyle": "自然写实电影光影与氛围风格"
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
                      "camera": "FIXED|PUSH_IN|PULL_OUT|FOLLOW|PAN_UP|ORBIT",
                      "characterName": "出场角色名（纯空镜可留空）",
                      "sceneName": "对应 scenes 中的场景名",
                      "visualPrompt": "真人写实电影画面描述（含光影、构图、人物微表情与动作）",
                      "narration": "忠实原著的电影旁白（叙事/心理/环境描写，无则留空）",
                      "dialogue": "原著人物真实对白（无对话则留空）",
                      "emotionMood": "原著氛围情绪",
                      "durationSeconds": 6
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val remoteChapterPayload = if (chapterText.length > MAX_REMOTE_NOVEL_CHARS) {
            val headLen = MAX_REMOTE_NOVEL_CHARS * 2 / 3
            val tailLen = MAX_REMOTE_NOVEL_CHARS - headLen
            "${chapterText.take(headLen)}\n\n……（本章正文较长，已保留首尾核心原文）……\n\n${chapterText.takeLast(tailLen)}"
        } else {
            chapterText
        }

        val userPrompt = """
            作品名：《${project.title}》
            题材：${project.genre.label}
            画幅：${aspect.displayName}（${aspect.ratio}）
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
            $remoteChapterPayload
        """.trimIndent()

        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { "deepseek-chat" })
            put("temperature", config.temperature.toDouble())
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

        (budgetGate ?: defaultBudgetGate)?.invoke(
            estimateLlmCallCostCny(body.length),
            "原著章节忠实改编(${config.modelName.ifBlank { "deepseek-chat" }})"
        )
        val resp = support.postJson(
            url = endpoint,
            bodyJson = body,
            headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
        )
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }

        val respJson = resp.parsedJson as? JsonObject
            ?: throw AdapterException(resp.code, "LLM 原著改编返回非 JSON 对象响应", resp.body)
        val content = JsonPathExtractor.firstNonBlank(
            respJson,
            "choices[0].message.content",
            "output.text"
        )
        if (content.isBlank()) {
            throw AdapterException(resp.code, "LLM 原著改编返回空文本内容", resp.body)
        }
        val cleanedJson = extractJsonPayload(content)
        val bundle = lenientJson.decodeFromString<GeneratedStoryboardBundle>(cleanedJson)
        val targetEpItem = bundle.episodes.firstOrNull { it.shots.isNotEmpty() }
            ?: throw AdapterException(resp.code, "LLM 原著改编返回空分镜列表", resp.body)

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
        return GeneratedScriptBundle(
            episode = mappedEpisode,
            shots = mapped.shots.map { it.copy(episodeId = mappedEpisode.id) },
            storyMemorySummary = updatedMemory,
            usedRemoteLlm = true,
            note = mapped.note,
            characters = mapped.characters,
            scenes = mapped.scenes
        )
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
        val safeTargetCount = targetShotCount.coerceIn(1, 20)
        val resolvedTitle = chapterTitle.trim().ifBlank { "第${safeChapterNumber}章" }
        val aspect = VideoAspectRatio.fromRatio(project.aspectRatio)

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
            val matchedCharacters = existingCharacters.filter { char ->
                char.name.isNotBlank() && segment.contains(char.name.trim())
            }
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
            val camera = when {
                idx == 0 && !hasDialogue -> CameraMovement.PULL_OUT
                hasDialogue -> if (idx % 2 == 0) CameraMovement.FIXED else CameraMovement.PUSH_IN
                idx == shotSegments.lastIndex -> CameraMovement.PULL_OUT
                idx % 2 == 0 -> CameraMovement.FOLLOW
                else -> CameraMovement.FIXED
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
            val framingHint = if (aspect.isLandscape) {
                "${aspect.ratio}电影宽屏真人实拍，自然光影与真实质感"
            } else {
                "${aspect.ratio}写实电影镜头，自然光影"
            }
            val visualPrompt = "$visualBasis$characterFragment$sceneFragment，$framingHint"
            val estimatedDuration = ((segment.length / 18) + 4).coerceIn(4, 10)

            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = epId,
                projectId = project.id,
                shotIndex = idx + 1,
                scale = scale,
                cameraMovement = camera,
                characterIds = matchedCharacters.map { it.id }.distinct(),
                visualPrompt = visualPrompt,
                dialogue = extractedDialogue,
                emotionMood = mood,
                durationSeconds = estimatedDuration,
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
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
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
        val trimmedPrev = previousSummary.trim()
        return if (trimmedPrev.isBlank()) {
            entry
        } else {
            val merged = "$trimmedPrev\n$entry"
            if (merged.length > 800) merged.takeLast(800) else merged
        }
    }

    private fun parseSplitNovelBundle(raw: String): SplitNovelBundle {
        val cleaned = extractJsonPayload(raw).trim()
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

        val lead = activeCharacters.firstOrNull()
        val foil = activeCharacters.getOrNull(1) ?: lead
        val leadName = lead?.name ?: "主角"
        val foilName = foil?.name ?: "对手"

        val segments = segmentNovelText(novelText, count)
        val results = mutableListOf<GeneratedScriptResult>()
        var runningMemory = ""

        segments.forEachIndexed { idx, segment ->
            val epNum = idx + 1
            val epId = "ep_${UUID.randomUUID().toString().take(8)}"
            val epTitle = buildProgressiveSplitTitle(epNum, count)
            val conflictSynopsis = extractConflictSynopsis(segment, epNum, leadName, foilName)
            val nextSegment = segments.getOrNull(idx + 1)
            val hookEnding = buildSplitHookEnding(epNum, count, segment, nextSegment, foilName)

            runningMemory = buildUpdatedMemorySummary(
                previousMemory = runningMemory,
                episodeNumber = epNum,
                title = epTitle,
                synopsis = conflictSynopsis,
                hookEnding = hookEnding
            )

            val shots = buildOfflineSplitShots(
                epId = epId,
                project = project,
                segment = segment,
                hookEnding = hookEnding,
                lead = lead,
                foil = foil,
                activeScenes = activeScenes
            )

            val episode = Episode(
                id = epId,
                projectId = project.id,
                episodeNumber = epNum,
                title = epTitle,
                synopsis = conflictSynopsis,
                hookEnding = hookEnding,
                storyMemorySummary = runningMemory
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

    private fun buildProgressiveSplitTitle(epNum: Int, totalCount: Int): String {
        if (totalCount == 1) return "第1集：开局撕破脸·终局逆转"
        return when {
            epNum == 1 -> "第1集：开局撕破脸"
            epNum == totalCount -> "第${epNum}集：终局逆转"
            epNum == 2 -> "第2集：步步紧逼·暗流涌动"
            epNum == 3 -> "第3集：正面交锋·底牌初现"
            epNum == 4 -> "第4集：危机升级·舆论反噬"
            epNum == 5 -> "第5集：真相撕裂·局势倾斜"
            epNum == 6 -> "第6集：绝境反杀·众叛亲离"
            epNum == 7 -> "第7集：幕后现身·生死对峙"
            epNum == 8 -> "第8集：铁证如山·全盘翻案"
            else -> "第${epNum}集：高能爆发·清算时刻"
        }
    }

    private fun extractConflictSynopsis(
        segment: String,
        epNum: Int,
        leadName: String,
        foilName: String
    ): String {
        val sentences = Regex("[^。！？；.!?\n]+[。！？；.!?\n]?")
            .findAll(segment)
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
            .toList()
        val conflictKeywords = listOf("撕", "跪", "滚", "杀", "骗", "真相", "秘密", "合同", "股份", "身份", "反转", "质问", "冷笑", "怒", "！", "？", "「", "“")
        val highlighted = sentences.firstOrNull { s ->
            conflictKeywords.any { kw -> s.contains(kw) }
        } ?: sentences.firstOrNull() ?: segment
        val compact = highlighted.replace(Regex("\\s+"), " ").trim().let {
            if (it.length > 90) "${it.take(90)}…" else it
        }
        return "第${epNum}集核心冲突（${leadName} vs ${foilName}）：$compact"
    }

    private fun buildSplitHookEnding(
        epNum: Int,
        totalCount: Int,
        currentSegment: String,
        nextSegment: String?,
        foilName: String
    ): String {
        val anchorSource = nextSegment?.takeIf { it.isNotBlank() } ?: currentSegment
        val tailSnippet = anchorSource.replace(Regex("\\s+"), " ").trim().let {
            if (it.length > 26) it.take(26) else it
        }
        return if (epNum < totalCount) {
            "下集预告：${tailSnippet}……${foilName}未曾料到的真正底牌即将引爆！"
        } else {
            "下集预告：${tailSnippet}……终局余波未平，神秘幕后推手悄然现身！"
        }
    }

    private fun buildOfflineSplitShots(
        epId: String,
        project: DramaProject,
        segment: String,
        hookEnding: String,
        lead: CharacterAsset?,
        foil: CharacterAsset?,
        activeScenes: List<SceneAsset>
    ): List<StoryboardShot> {
        val leadName = lead?.name ?: "主角"
        val foilName = foil?.name ?: "对手"
        val sentences = Regex("[^。！？；.!?\n]+[。！？；.!?\n]?")
            .findAll(segment)
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
            .toList()
        val fallbackSnippet = segment.replace(Regex("\\s+"), " ").trim().take(48)
        fun pickSlice(idx: Int): String {
            if (sentences.isEmpty()) return fallbackSnippet
            val raw = sentences[idx.coerceIn(0, sentences.lastIndex)]
            return if (raw.length > 52) "${raw.take(52)}…" else raw
        }

        val extractedDialogues = Regex("[「“\"]([^」”\"\\n]{2,40})[」”\"]")
            .findAll(segment)
            .map { "「${it.groupValues[1].trim()}」" }
            .toList()

        val defaultDialogues = listOf(
            "「别急着嚣张，你很快就会看清谁才是真正的掌控者。」",
            "「凭你也敢在这里指手画脚？今天我就要让你彻底出局！」",
            "「你确定要当着所有人的面，把这层窗户纸捅破吗？」",
            "「看看这份证据上的签名——现在，游戏规则由我改写！」",
            "「这仅仅是开始，下一秒，轮到你付出代价。」"
        )

        val endScale = if (project.genre == DramaGenre.AI_COMIC) ShotScale.WS else ShotScale.MS
        val beats = listOf(
            Triple(ShotScale.ECU, CameraMovement.PUSH_IN, "开场钩子特写（ECU）：${pickSlice(0)}，${leadName}眼神骤冷、指节发白"),
            Triple(ShotScale.OTS, CameraMovement.FOLLOW, "正反打对话（OTS）：${leadName}与${foilName}沿180°轴线对峙，${pickSlice(sentences.size / 4)}"),
            Triple(ShotScale.CU, CameraMovement.PUSH_IN, "正反打反压迫（CU）：${foilName}强装镇定却眼神闪躲，${pickSlice(sentences.size / 2)}"),
            Triple(ShotScale.ECU, CameraMovement.ORBIT, "反转爆点微表情（ECU）：${leadName}甩手亮出铁证，${pickSlice((sentences.size * 3) / 4)}"),
            Triple(endScale, CameraMovement.PULL_OUT, "卡点断章收尾（${endScale.name}）：全场哗然，${hookEnding}")
        )
        val moods = listOf("黄金钩子", "高压对峙", "针锋相对", "反转爆点", "卡点悬念")

        return beats.mapIndexed { idx, (scale, camera, promptCore) ->
            val boundScene = activeScenes[idx % activeScenes.size]
            val charIds = when (idx) {
                0 -> listOfNotNull(lead?.id)
                1 -> listOfNotNull(lead?.id, foil?.id).distinct()
                2 -> listOfNotNull(foil?.id ?: lead?.id)
                else -> listOfNotNull(lead?.id, foil?.id).distinct()
            }
            val dialogue = extractedDialogues.getOrNull(idx) ?: defaultDialogues[idx]
            StoryboardShot(
                id = "shot_${UUID.randomUUID().toString().take(8)}",
                episodeId = epId,
                projectId = project.id,
                shotIndex = idx + 1,
                scale = scale,
                cameraMovement = camera,
                characterIds = charIds,
                visualPrompt = "$promptCore，场景：${boundScene.name}（${boundScene.lightingStyle}），${project.genre.label}风格，9:16竖屏电影级光影",
                dialogue = dialogue,
                emotionMood = moods[idx],
                durationSeconds = 5,
                providerId = project.defaultProviderId,
                status = ShotStatus.DRAFT,
                sceneId = boundScene.id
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
        note: String
    ): GeneratedScriptResult {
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
        val foilName = foil?.name ?: "对手"
        val leadOutfitHint = lead?.outfitState?.trim()?.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()

        val prevHook = latestEpisode?.hookEnding?.trim().orEmpty()
            .ifBlank { previousLastShot?.dialogue?.trim().orEmpty() }
            .ifBlank { "${project.title.trim().ifBlank { "本剧" }}悬念升级" }
        val prevShotVisualHint = previousLastShot?.visualPrompt?.trim()?.take(40).orEmpty()

        val epId = "ep_${UUID.randomUUID().toString().take(8)}"
        val epTitle = "第${nextEpisodeNumber}集：承接「${prevHook.take(14)}」破局反击"
        val epSynopsis = "紧接上集悬念「$prevHook」，${leadName}${leadOutfitHint}在绝境中亮出全新底牌，正面反制${foilName}。"
        val nextHook = "第${nextEpisodeNumber}集终极悬念：${foilName}手机骤响，幕后真正操控者现身……"
        val updatedMemory = buildUpdatedMemorySummary(
            previousMemory = previousMemorySummary,
            episodeNumber = nextEpisodeNumber,
            title = epTitle,
            synopsis = epSynopsis,
            hookEnding = nextHook
        )

        val continuationBeats = if (project.genre != DramaGenre.AI_COMIC) {
            listOf(
                Triple(
                    ShotScale.OTS,
                    CameraMovement.PUSH_IN,
                    "紧接上集悬念「$prevHook」${if (prevShotVisualHint.isNotBlank()) "（承接末镜：$prevShotVisualHint）" else ""}：${leadName}${leadOutfitHint}推门走近与${foilName}正面对峙，过肩机位（OTS）沿180°轴线建立压迫感，${leadName}攥紧证物指节发白"
                ),
                Triple(
                    ShotScale.CU,
                    CameraMovement.PUSH_IN,
                    "反打特写（CU）：${foilName}强装冷笑试图压场，却在看清${leadName}手中证物后眼神闪躲、喉结微动"
                ),
                Triple(
                    ShotScale.ECU,
                    CameraMovement.FIXED,
                    "情绪微表情大特写（ECU）：${leadName}${leadOutfitHint}甩手将铁证拍在桌面，${foilName}瞳孔骤缩、指节发白僵在原地"
                ),
                Triple(
                    ShotScale.MS,
                    CameraMovement.PULL_OUT,
                    "中景（MS）收束反转：众人骇然退步，${leadName}逼视${foilName}留下一句致命卡点悬念后转身推门"
                )
            )
        } else {
            listOf(
                Triple(
                    ShotScale.ECU,
                    CameraMovement.PUSH_IN,
                    "紧接上集悬念「$prevHook」${if (prevShotVisualHint.isNotBlank()) "（承接末镜：$prevShotVisualHint）" else ""}：${leadName}${leadOutfitHint}瞳孔骤缩，眼神瞬间凌厉反击"
                ),
                Triple(
                    ShotScale.CU,
                    CameraMovement.ORBIT,
                    "${foilName}冷笑逼近试图压场，却在看清${leadName}手中证物后脸色剧变"
                ),
                Triple(
                    ShotScale.MS,
                    CameraMovement.PAN_UP,
                    "${leadName}${leadOutfitHint}缓步起身，反手亮出关键铁证，局势瞬间完成高能反转"
                ),
                Triple(
                    ShotScale.WS,
                    CameraMovement.PULL_OUT,
                    "全景定格：众人骇然退步，${leadName}逼视${foilName}留下一句致命卡点悬念"
                )
            )
        }
        val continuationDialogues = listOf(
            "「你以为刚才那就是结局？真正的局，现在才算揭幕。」",
            "「不可能！这份绝密档案怎么会在你手里？！」",
            "「从你按下那个开关开始，主动权就已经换人了。」",
            "「别急着求饶，看看你身后大屏幕上的名字是谁。」"
        )
        val continuationMoods = listOf("悬念承接", "高压逼近", "高能反转", "强卡点断章")

        val shots = continuationBeats.mapIndexed { idx, (scale, camera, promptCore) ->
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
                cameraMovement = camera,
                characterIds = charIds,
                visualPrompt = "$promptCore，场景：${boundScene.name}（${boundScene.lightingStyle}），${project.genre.label}风格，9:16竖屏电影级光影",
                dialogue = continuationDialogues[idx],
                emotionMood = continuationMoods[idx],
                durationSeconds = 5,
                providerId = project.defaultProviderId,
                status = ShotStatus.DRAFT,
                sceneId = boundScene.id
            )
        }

        val episode = Episode(
            id = epId,
            projectId = project.id,
            episodeNumber = nextEpisodeNumber,
            title = epTitle,
            synopsis = epSynopsis,
            hookEnding = nextHook,
            storyMemorySummary = updatedMemory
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
        val currentEntry = "第${episodeNumber}集《${title}》：${synopsis}；卡点：${hookEnding}"
        val trimmedPrev = previousMemory.trim()
        return if (trimmedPrev.isBlank()) {
            currentEntry
        } else {
            val merged = "$trimmedPrev\n$currentEntry"
            if (merged.length > 600) merged.takeLast(600) else merged
        }
    }

    suspend fun extractStoryBible(
        config: LlmModelConfig,
        title: String,
        genre: DramaGenre,
        sampledNovelText: String,
        budgetGate: (suspend (estimatedCostCny: Double, label: String) -> Unit)? = null
    ): Result<String> {
        val trimmedSample = sampledNovelText.trim()
        if (config.apiKey.isBlank() || config.baseUrl.isBlank() || trimmedSample.isEmpty()) {
            return Result.success(buildLocalStoryBible(title, genre, trimmedSample))
        }

        return try {
            val base = support.normalizeBaseUrl(config.baseUrl)
            val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
                base
            } else {
                "$base/chat/completions"
            }

            val boundedSample = if (trimmedSample.length > MAX_STORY_BIBLE_SAMPLE_CHARS) {
                val headLen = MAX_STORY_BIBLE_SAMPLE_CHARS * 2 / 3
                val tailLen = MAX_STORY_BIBLE_SAMPLE_CHARS - headLen
                "${trimmedSample.take(headLen)}\n……（中间略）……\n${trimmedSample.takeLast(tailLen)}"
            } else {
                trimmedSample
            }

            val systemPrompt = """
                你是长篇小说改编短剧的世界观总策划。
                请从小说采样文本中用极简结构化中文提炼《故事圣经（Story Bible）》，总字数控制在 400 字以内，严格包含：
                1. 【核心人物】主要角色姓名、身份与关系；
                2. 【时代与世界观】故事所处时代背景、空间规则与视觉基调；
                3. 【核心设定与冲突】主角金手指/关键道具/主线矛盾。
                直接输出纯文本摘要，不要输出多余客套语或思考过程。
            """.trimIndent()

            val userPrompt = """
                作品：《${title.trim().ifBlank { "未命名作品" }}》
                题材：${genre.label}
                小说采样内容：
                $boundedSample
            """.trimIndent()

            val body = buildJsonObject {
                put("model", config.modelName.ifBlank { "deepseek-chat" })
                put("temperature", config.temperature.toDouble().coerceIn(0.1, 0.7))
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

            (budgetGate ?: defaultBudgetGate)?.invoke(
                estimateLlmCallCostCny(body.length),
                "故事圣经提炼(${config.modelName.ifBlank { "deepseek-chat" }})"
            )
            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "世界观提炼返回非 JSON 对象响应", resp.body)
            val rawContent = JsonPathExtractor.firstNonBlank(
                respJson,
                "choices[0].message.content",
                "output.text"
            )
            val cleaned = stripReasoningThinkBlocks(rawContent).trim()
            if (cleaned.isBlank()) {
                Result.success(buildLocalStoryBible(title, genre, trimmedSample))
            } else {
                Result.success(cleaned)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            Result.failure(be)
        } catch (_: Exception) {
            Result.success(buildLocalStoryBible(title, genre, trimmedSample))
        }
    }

    private fun buildLocalStoryBible(
        title: String,
        genre: DramaGenre,
        sampledNovelText: String
    ): String {
        val safeTitle = title.trim().ifBlank { "未命名作品" }
        val eraSetting = when (genre) {
            DramaGenre.ANCIENT_MYSTERY -> "古代权谋与探案背景，青砖古街、府衙公堂与夜雨灯火质感"
            DramaGenre.CYBER_SCI_FI -> "近未来赛博/末世科幻世界观，高反差霓虹都市与算力生存法则"
            DramaGenre.AI_COMIC -> "高燃幻想/国漫异能世界观，强能量特效与升级试炼体系"
            DramaGenre.DOMINEERING_CEO -> "现代都市豪门与商战职场背景，身份反差与情感拉扯"
            DramaGenre.GOD_OF_WAR -> "现代都市隐世强者回归背景，以弱胜强、亮明底牌打脸逆袭"
            else -> "现代强冲突短剧世界观，快节奏反转与高频情感张力"
        }

        val normalizedLines = sampledNovelText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val speakerRegex = Regex("([\\u4e00-\\u9fa5]{2,4})(?:冷笑|笑道|问道|说道|道|喊道|沉声|低声|怒道|轻声|咬牙|皱眉|抬头|转身)")
        val detectedNames = speakerRegex.findAll(sampledNovelText)
            .map { it.groupValues[1] }
            .filterNot { it in LOCAL_BIBLE_STOPWORDS }
            .distinct()
            .take(5)
            .toList()
        val characterLine = if (detectedNames.isNotEmpty()) {
            detectedNames.joinToString("、")
        } else {
            buildDefaultOfflineCharacters(projectId = "local", genre = genre)
                .joinToString("、") { "${it.name}（${it.roleTag}）" }
        }

        val excerpt = normalizedLines
            .filterNot { it.startsWith("第") && it.length <= 24 }
            .take(3)
            .joinToString(" ")
            .let { text ->
                when {
                    text.isBlank() -> "围绕《$safeTitle》展开的高冲突主线推进与伏笔回收。"
                    text.length > 180 -> "${text.take(180)}…"
                    else -> text
                }
            }

        return buildString {
            appendLine("【剧名】《$safeTitle》")
            appendLine("【时代与世界观】${genre.label}：$eraSetting")
            appendLine("【核心人物】$characterLine")
            append("【核心设定与主线】$excerpt")
        }
    }

    internal fun stripReasoningThinkBlocks(raw: String): String {
        if (raw.isEmpty()) return ""
        var cleaned = THINK_BLOCK_REGEX.replace(raw, "")
        val orphanThinkClose = cleaned.lastIndexOf("</think>", ignoreCase = true)
        if (orphanThinkClose >= 0) {
            cleaned = cleaned.substring(orphanThinkClose + "</think>".length)
        }
        return cleaned.trim()
    }

    internal fun extractJsonPayload(raw: String): String {
        val trimmed = stripReasoningThinkBlocks(raw)
        if (trimmed.isEmpty()) return ""
        val fenceRegex = Regex("```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]*?)```")
        val fencedBlocks = fenceRegex.findAll(trimmed)
            .map { it.groupValues[1].trim() }
            .filter { it.isNotEmpty() }
            .toList()
        val preferredFenced = fencedBlocks.firstOrNull { it.startsWith("{") || it.startsWith("[") }
        if (preferredFenced != null) {
            if (isValidStrictJson(preferredFenced)) {
                return preferredFenced
            }
            repairTruncatedJson(preferredFenced)?.let { return it }
            return preferredFenced
        }
        if (fencedBlocks.isNotEmpty()) return fencedBlocks.first()

        val unclosedFenceRegex = Regex("```(?:[a-zA-Z0-9_-]+)?\\s*([\\s\\S]+)$")
        val candidateSource = unclosedFenceRegex.find(trimmed)
            ?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: trimmed

        val firstBracket = candidateSource.indexOf('[')
        val firstBrace = candidateSource.indexOf('{')
        val startIndices = listOf(firstBracket, firstBrace)
            .filter { it >= 0 }
            .sorted()

        // 1. Prefer a complete, balanced, strictly valid JSON container (ignores prose tags like [编剧提示])
        for (startIdx in startIndices) {
            val balanced = extractBalancedJsonFrom(candidateSource, startIdx)
            if (balanced != null && isValidStrictJson(balanced)) {
                return balanced
            }
        }

        // 2. Repair truncated mid-stream JSON by backtracking to completed container boundaries ('}' / ']')
        for (startIdx in startIndices) {
            val repaired = repairTruncatedJson(candidateSource.substring(startIdx))
            if (repaired != null) {
                return repaired
            }
        }

        val lastBracket = candidateSource.lastIndexOf(']')
        val lastBrace = candidateSource.lastIndexOf('}')
        val hasBracketRange = firstBracket >= 0 && lastBracket > firstBracket
        val hasBraceRange = firstBrace >= 0 && lastBrace > firstBrace
        if (hasBracketRange && (!hasBraceRange || firstBracket < firstBrace)) {
            return candidateSource.substring(firstBracket, lastBracket + 1)
        }
        return if (hasBraceRange) {
            candidateSource.substring(firstBrace, lastBrace + 1)
        } else {
            candidateSource
        }
    }

    private fun extractBalancedJsonFrom(source: String, startIdx: Int): String? {
        if (startIdx !in source.indices) return null
        val openChar = source[startIdx]
        if (openChar != '{' && openChar != '[') return null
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
                    if (stack.isEmpty()) return source.substring(startIdx, i + 1)
                }
            }
        }
        return null
    }

    private fun isValidStrictJson(candidate: String): Boolean {
        if (candidate.isBlank()) return false
        val element = runCatching { Json.parseToJsonElement(candidate) }.getOrNull() ?: return false
        return when (element) {
            is JsonObject -> true
            is kotlinx.serialization.json.JsonArray -> element.isNotEmpty() && element.all { it is JsonObject }
            else -> false
        }
    }

    private fun repairTruncatedJson(truncated: String): String? {
        val clean = truncated.trim()
        if (clean.isEmpty() || (clean[0] != '{' && clean[0] != '[')) return null

        // Collect completed container boundaries ('}' / ']') outside strings so we salvage only
        // complete objects/arrays and never fabricate half-truncated string values or empty stubs.
        val cutPoints = mutableListOf<Int>()
        var inString = false
        var escaped = false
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
                '}', ']' -> cutPoints.add(i + 1)
            }
        }

        val maxBacktrackSteps = 64
        var steps = 0
        for (idx in cutPoints.size - 1 downTo 0) {
            if (steps++ >= maxBacktrackSteps) break
            val cutPos = cutPoints[idx]
            if (cutPos <= 1 || cutPos > clean.length) continue
            val prefix = clean.substring(0, cutPos)
            val candidate = closeOpenJsonPrefix(prefix) ?: continue
            if (isValidStrictJson(candidate)) {
                return candidate
            }
        }
        return null
    }

    private fun closeOpenJsonPrefix(prefix: String): String? {
        val sb = StringBuilder(prefix.trimEnd())
        if (sb.isEmpty()) return null

        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (i in 0 until sb.length) {
            val ch = sb[i]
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
                }
                ']' -> {
                    if (stack.isEmpty() || stack.last() != '[') return null
                    stack.removeLast()
                }
            }
        }

        if (inString) {
            if (escaped && sb.isNotEmpty() && sb[sb.length - 1] == '\\') {
                sb.deleteCharAt(sb.length - 1)
            }
            sb.append('"')
        } else {
            while (sb.isNotEmpty() && (sb[sb.length - 1].isWhitespace() || sb[sb.length - 1] == ',')) {
                sb.deleteCharAt(sb.length - 1)
            }
        }

        for (i in stack.size - 1 downTo 0) {
            sb.append(if (stack[i] == '{') '}' else ']')
        }
        return sb.toString()
    }

    private fun mapBundleToDomain(
        projectId: String,
        existingCharacters: List<CharacterAsset>,
        existingScenes: List<SceneAsset> = emptyList(),
        defaultProviderId: String,
        bundle: GeneratedStoryboardBundle,
        usedRemote: Boolean,
        note: String
    ): ScriptGenerationOutput {
        val existingByName = existingCharacters
            .filter { it.name.isNotBlank() }
            .associateBy { it.name.trim().lowercase() }

        val resolvedBundleCharacters = mutableListOf<CharacterAsset>()
        val seenCharKeys = mutableSetOf<String>()
        bundle.characters.forEachIndexed { idx, item ->
            val trimmedName = item.name.trim()
            if (trimmedName.isBlank()) return@forEachIndexed
            val key = trimmedName.lowercase()
            if (!seenCharKeys.add(key)) return@forEachIndexed

            val reused = existingByName[key]
            if (reused != null) {
                resolvedBundleCharacters.add(reused)
            } else {
                val roleTag = item.roleTag.trim().ifBlank { if (idx == 0) "主角" else "配角" }
                val voiceStyle = item.voiceStyle.trim().ifBlank { defaultVoiceStyleForRole(roleTag) }
                val voiceId = item.voiceId.trim().ifBlank { inferVoiceId(roleTag, voiceStyle) }
                val appearance = item.appearancePrompt.trim()
                    .ifBlank { "${trimmedName}，立体五官，竖屏微短剧主演质感" }
                val wardrobe = item.wardrobePrompt.trim()
                    .ifBlank { "${trimmedName}标志性定妆服饰" }
                resolvedBundleCharacters.add(
                    CharacterAsset(
                        id = "char_${UUID.randomUUID().toString().take(8)}",
                        projectId = projectId,
                        name = trimmedName,
                        roleTag = roleTag,
                        appearancePrompt = appearance,
                        wardrobePrompt = wardrobe,
                        voiceStyle = voiceStyle,
                        accentColor = DEFAULT_CHARACTER_COLORS[idx % DEFAULT_CHARACTER_COLORS.size],
                        voiceId = voiceId
                    )
                )
            }
        }

        val allCharactersForMatching = LinkedHashMap<String, CharacterAsset>().apply {
            existingCharacters.forEach { put(it.id, it) }
            resolvedBundleCharacters.forEach { put(it.id, it) }
        }.values.toList()

        val existingScenesByName = existingScenes
            .filter { it.name.isNotBlank() }
            .associateBy { it.name.trim().lowercase() }

        val parsedScenes = mutableListOf<SceneAsset>()
        val seenSceneKeys = mutableSetOf<String>()
        bundle.scenes.forEach { item ->
            val trimmedName = item.name.trim()
            if (trimmedName.isBlank()) return@forEach
            val key = trimmedName.lowercase()
            if (!seenSceneKeys.add(key)) return@forEach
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
                            .ifBlank { "${trimmedName}，9:16竖屏电影级短剧实景空间" },
                        lightingStyle = item.lightingStyle.trim().ifBlank { "霓虹冷青与暖金强对比" }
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
                    title = epItem.title.trim().ifBlank { "第${epNum}集" },
                    synopsis = epItem.synopsis.trim(),
                    hookEnding = epItem.hookEnding.trim(),
                    storyMemorySummary = epItem.storyMemorySummary.ifBlank { bundle.storyMemorySummary }
                )
            )
            epItem.shots.forEachIndexed { sIdx, sItem ->
                val matchedCharIds = resolveShotCharacterIds(
                    characterName = sItem.characterName,
                    visualPrompt = sItem.visualPrompt,
                    characters = allCharactersForMatching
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
                        cameraMovement = runCatching { CameraMovement.valueOf(sItem.camera.trim().uppercase()) }
                            .getOrDefault(CameraMovement.PUSH_IN),
                        characterIds = matchedCharIds,
                        visualPrompt = sItem.visualPrompt,
                        dialogue = sItem.dialogue,
                        emotionMood = sItem.emotionMood,
                        durationSeconds = sItem.durationSeconds.coerceIn(4, 10),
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

    internal fun resolveShotCharacterIds(
        characterName: String,
        visualPrompt: String,
        characters: List<CharacterAsset>
    ): List<String> {
        if (characters.isEmpty()) return emptyList()
        val matched = LinkedHashSet<String>()
        val rawCharField = characterName.trim()
        if (rawCharField.isNotEmpty()) {
            val tokens = CHARACTER_NAME_DELIMITER_REGEX
                .split(rawCharField)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val exactOrTokenMatches = characters.filter { ch ->
                val name = ch.name.trim()
                name.isNotEmpty() && (
                    rawCharField.equals(name, ignoreCase = true) ||
                        tokens.any { token -> token.equals(name, ignoreCase = true) }
                    )
            }
            if (exactOrTokenMatches.isNotEmpty()) {
                exactOrTokenMatches.forEach { matched.add(it.id) }
            } else {
                characters.forEach { ch ->
                    val name = ch.name.trim()
                    if (name.length >= 2 && rawCharField.contains(name, ignoreCase = true)) {
                        matched.add(ch.id)
                    }
                }
            }
        }
        if (visualPrompt.isNotBlank()) {
            characters.forEach { ch ->
                val name = ch.name.trim()
                if (name.length >= 2 && visualPrompt.contains(name, ignoreCase = true)) {
                    matched.add(ch.id)
                }
            }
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
        if (target.isNotBlank()) {
            scenes.firstOrNull { it.name.equals(target, ignoreCase = true) }?.let { return it.id }
            scenes.firstOrNull {
                it.name.contains(target, ignoreCase = true) || target.contains(it.name, ignoreCase = true)
            }?.let { return it.id }
        }
        return scenes.firstOrNull { it.name.isNotBlank() && visualPrompt.contains(it.name) }?.id.orEmpty()
    }

    private fun defaultVoiceStyleForRole(roleTag: String): String {
        return when {
            roleTag.contains("女") || roleTag.contains("千金") || roleTag.contains("夫人") -> "清冷御姐女声"
            roleTag.contains("总") || roleTag.contains("反派") || roleTag.contains("王") -> "低沉压迫感霸总音"
            else -> "磁性低沉青年音"
        }
    }

    private fun inferVoiceId(roleTag: String, voiceStyle: String): String {
        val combined = "$roleTag $voiceStyle"
        return when {
            combined.contains("甜") || combined.contains("少女") -> "zh_female_sweet"
            combined.contains("女") || combined.contains("御姐") || combined.contains("千金") -> "zh_female_cold"
            combined.contains("霸总") || combined.contains("反派") || combined.contains("威严") -> "zh_male_boss"
            else -> "zh_male_calm"
        }
    }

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
                    appearancePrompt = "28岁冷峻禁欲系总裁，剑眉星目，轮廓立体",
                    wardrobePrompt = "定制黑色高定西装配暗金领带夹",
                    voiceStyle = "低沉磁性霸总音",
                    accentColor = 0xFFFFB800,
                    voiceId = "zh_male_boss"
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "苏晚晴",
                    roleTag = "女主",
                    appearancePrompt = "24岁清冷倔强美人，明眸微冷，气质脱俗",
                    wardrobePrompt = "香槟丝绸礼服外披珍珠披肩",
                    voiceStyle = "清冷御姐女声",
                    accentColor = 0xFFEC4899,
                    voiceId = "zh_female_cold"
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
                    voiceStyle = "沉稳冷冽青年音",
                    accentColor = 0xFFFFB800,
                    voiceId = "zh_male_calm"
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "云璃",
                    roleTag = "女主",
                    appearancePrompt = "22岁机敏古装奇女子，束发英气，神色沉静",
                    wardrobePrompt = "朱红刺绣劲装配玉佩短刃",
                    voiceStyle = "清亮果决女声",
                    accentColor = 0xFFEA580C,
                    voiceId = "zh_female_cold"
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
                    voiceStyle = "冷静克制青年音",
                    accentColor = 0xFF06B6D4,
                    voiceId = "zh_male_calm"
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "白霜",
                    roleTag = "对手",
                    appearancePrompt = "26岁财阀安全局冷艳长官，银灰短发，气场凌厉",
                    wardrobePrompt = "纯白高领战术制服与全息单片镜",
                    voiceStyle = "冷傲御姐女声",
                    accentColor = 0xFF8B5CF6,
                    voiceId = "zh_female_cold"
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
                    voiceStyle = "热血少年音",
                    accentColor = 0xFFFFB800,
                    voiceId = "zh_male_calm"
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "洛星河",
                    roleTag = "女主",
                    appearancePrompt = "19岁银发高冷圣女，长发飘逸，星光环绕",
                    wardrobePrompt = "星蓝渐变轻纱礼裙配银色法杖",
                    voiceStyle = "清灵少女音",
                    accentColor = 0xFF38BDF8,
                    voiceId = "zh_female_sweet"
                )
            )
            else -> listOf(
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "叶尘",
                    roleTag = "男主",
                    appearancePrompt = "27岁隐世战神青年，目光如炬，气场沉稳威严",
                    wardrobePrompt = "玄黑修身风衣配黑金龙纹令牌",
                    voiceStyle = "磁性低沉青年音",
                    accentColor = 0xFFFFB800,
                    voiceId = "zh_male_calm"
                ),
                CharacterAsset(
                    id = "char_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "顾明轩",
                    roleTag = "反派",
                    appearancePrompt = "29岁嚣张豪门公子，眉眼轻蔑，油头精致",
                    wardrobePrompt = "酒红丝绒礼服西装配名贵腕表",
                    voiceStyle = "傲慢挑衅男声",
                    accentColor = 0xFFEF4444,
                    voiceId = "zh_male_boss"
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
                    name = "顶层落地窗总裁办",
                    environmentPrompt = "百米高空摩天大楼顶层总裁办公室，整面落地玻璃俯瞰璀璨城市夜景，黑曜石办公桌与冷峻极简陈设",
                    lightingStyle = "冷青城市霓虹逆光与室内暖金台灯强对比"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "豪门水晶晚宴大厅",
                    environmentPrompt = "奢华挑高水晶吊灯宴会厅，香槟塔、大理石长廊与红毯主舞台，9:16竖屏纵深构图",
                    lightingStyle = "高奢暖金主光配合冷调环境轮廓光"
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
                    environmentPrompt = "未来赛博都市高空连廊，巨型全息投影广告与悬浮数据矩阵，雨水打在金属护栏上泛起电光",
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
                    name = "浮空秘境觉醒广场",
                    environmentPrompt = "云海之上的宏伟玄幻浮空石台，古老符文阵法闪烁金光，远景可见断裂神殿与流云",
                    lightingStyle = "高饱和史诗丁达尔圣光与暮紫天际线"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "星辉次元神殿",
                    environmentPrompt = "星河穹顶下的琉璃立柱神殿，悬浮水晶法阵与流动星尘，极具国漫史诗纵深感",
                    lightingStyle = "星蓝流光与金色能量粒子强对比"
                )
            )
            else -> listOf(
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "暴雨天穹大厦门口",
                    environmentPrompt = "都市金融中心奢华大厦正门，暴雨倾盆地面霓虹倒影斑驳，黑伞与豪车列队营造强烈压迫感",
                    lightingStyle = "暴雨冷青夜色与鎏金大厅逆光强对比"
                ),
                SceneAsset(
                    id = "scene_${UUID.randomUUID().toString().take(8)}",
                    projectId = projectId,
                    name = "顶层家族议事厅",
                    environmentPrompt = "气势恢宏的现代豪门议事大厅，环形阶梯与巨幅落地窗，极具权力对峙戏剧张力",
                    lightingStyle = "电影级暖金顶光与高对比冷暗阴影"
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
        note: String
    ): ScriptGenerationOutput {
        val generatedCharacters = if (characters.isEmpty()) {
            buildDefaultOfflineCharacters(projectId, genre)
        } else {
            emptyList()
        }
        val activeCharacters = if (characters.isNotEmpty()) characters else generatedCharacters
        val generatedScenes = buildDefaultOfflineScenes(projectId, genre)

        val leadName = activeCharacters.firstOrNull()?.name ?: "主角"
        val foilName = activeCharacters.getOrNull(1)?.name ?: "对手"
        val leadId = activeCharacters.firstOrNull()?.id
        val foilId = activeCharacters.getOrNull(1)?.id
        val safeTitle = title.trim().ifBlank { "本剧" }
        val compactPremise = premise.trim().ifBlank { safeTitle }.let { if (it.length > 80) "${it.take(80)}…" else it }

        val beatTemplates = if (genre != DramaGenre.AI_COMIC) {
            listOf(
                Triple(ShotScale.OTS, CameraMovement.PUSH_IN, "黄金三秒强冲突开场：$compactPremise，${leadName}推门而入与${foilName}正面对峙，过肩机位（OTS）沿180°轴线建立压迫感，${leadName}指节发白攥紧底牌"),
                Triple(ShotScale.CU, CameraMovement.PUSH_IN, "反打特写（CU）：${foilName}强撑冷笑挑衅，眼神闪躲却被${leadName}逼视得连退半步"),
                Triple(ShotScale.ECU, CameraMovement.FIXED, "情绪微表情大特写（ECU）：${leadName}甩手亮出绝密铁证，${foilName}瞳孔骤缩、指节发白失神僵立"),
                Triple(ShotScale.MS, CameraMovement.PULL_OUT, "中景（MS）收束反转：全场宾客哗然失色，${leadName}整衣转身推门离场留下致命悬念")
            )
        } else {
            listOf(
                Triple(ShotScale.ECU, CameraMovement.PUSH_IN, "黄金三秒强冲突开场：$compactPremise ，霓虹与高光打在${leadName}冷峻脸庞上"),
                Triple(ShotScale.CU, CameraMovement.ORBIT, "${foilName}当众冷笑挑衅，周围人群目光聚焦，气氛瞬间剑拔弩张"),
                Triple(ShotScale.MS, CameraMovement.PAN_UP, "${leadName}缓缓抬眸释放压迫感，隐藏身份或神秘底牌触发金色光效反转"),
                Triple(ShotScale.WS, CameraMovement.PULL_OUT, "全景爆发名场面：全场震惊失色，${leadName}留下一句悬念金句转身离场")
            )
        }
        val dialogueTemplates = listOf(
            "「记住你刚才说过的每一个字，三分钟后，你会跪着收回去。」",
            "「凭你？也配在$safeTitle 的局里和我谈条件？」",
            "「系统已确认最高权限——现在，轮到我出牌了。」",
            "「这只是第一份礼物，真正的清算才刚刚开始！」"
        )
        val moods = listOf("黄金钩子", "高压对峙", "强反转爆发", "卡点悬念")

        val episodes = mutableListOf<Episode>()
        val shots = mutableListOf<StoryboardShot>()

        for (epIdx in 1..episodeCount.coerceIn(1, 6)) {
            val epId = "ep_${UUID.randomUUID().toString().take(8)}"
            val epTitle = when (epIdx) {
                1 -> "第1集：暴雨惊变，${leadName}绝地亮牌"
                2 -> "第2集：三分钟反转，全场恭迎归位"
                else -> "第${epIdx}集：${genre.label}终极风暴"
            }
            episodes.add(
                Episode(
                    id = epId,
                    projectId = projectId,
                    episodeNumber = epIdx,
                    title = epTitle,
                    synopsis = "$compactPremise（第${epIdx}集：冲突升级与身份揭晓）",
                    hookEnding = "镜头定格：神秘来电显示一行绝密编号……"
                )
            )
            val totalShotsInEp = shotsPerEpisode.coerceIn(2, 6)
            for (sIdx in 0 until totalShotsInEp) {
                val (scale, cam, promptTpl) = beatTemplates[sIdx % beatTemplates.size]
                val charIds = if (scale == ShotScale.OTS) {
                    listOfNotNull(leadId, foilId).distinct()
                } else {
                    when (sIdx % 3) {
                        0 -> listOfNotNull(leadId)
                        1 -> listOfNotNull(foilId ?: leadId)
                        else -> listOfNotNull(leadId, foilId)
                    }
                }
                val boundScene = generatedScenes[sIdx % generatedScenes.size]
                shots.add(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = projectId,
                        shotIndex = sIdx + 1,
                        scale = scale,
                        cameraMovement = cam,
                        characterIds = charIds,
                        visualPrompt = "$promptTpl，场景：${boundScene.name}（${boundScene.lightingStyle}），${genre.label}风格，9:16竖屏电影级光影",
                        dialogue = dialogueTemplates[sIdx % dialogueTemplates.size],
                        emotionMood = moods[sIdx % moods.size],
                        durationSeconds = 5,
                        providerId = defaultProviderId,
                        status = ShotStatus.DRAFT,
                        sceneId = boundScene.id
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
        val cleanMissing = missingDialogues
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleanMissing.isEmpty()) return emptyList()

        val orderedShots = existingShots.sortedBy { it.shotIndex }
        if (config.apiKey.isBlank() || config.baseUrl.isBlank()) {
            return buildDeterministicFidelityPatches(
                episode = episode,
                orderedShots = orderedShots,
                missingDialogues = cleanMissing,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds
            )
        }

        return try {
            val base = support.normalizeBaseUrl(config.baseUrl)
            val endpoint = if (base.endsWith("/chat/completions", ignoreCase = true)) {
                base
            } else {
                "$base/chat/completions"
            }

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
                    "${shot.id} | #${shot.shotIndex} | [$lockTag] | ${shot.scale.name}/${shot.cameraMovement.name} | 角色:$charNames | 场景:$sceneName | 对白:$dlgSnippet | 画面:$visSnippet"
                }
            }
            val charCatalog = characters.joinToString("；") { "${it.id}:${it.name}(${it.roleTag})" }
                .ifBlank { "（无预置角色）" }
            val missingBlock = cleanMissing.mapIndexed { idx, line -> "${idx + 1}. $line" }.joinToString("\n")

            val systemPrompt = """
                你是短剧分镜忠实度修复编剧。
                任务：将漏掉的原著关键对白（missingDialogues）以最小改动补齐到现有分镜表中。
                规则：
                1. 只能输出两种 action：`UPDATE_SHOT`（修改未锁定分镜的对白）或 `INSERT_AFTER`（在目标分镜后插入新分镜）。
                2. 严禁对标记为 [LOCKED] 的分镜使用 `UPDATE_SHOT`（可在其后使用 `INSERT_AFTER`）。
                3. 尽量保留原著对白原意与金句措辞；`characterIds` 必须使用角色表中的角色 ID。
                4. 仅返回严格 JSON，格式如下：
                {
                  "patches": [
                    {
                      "action": "UPDATE_SHOT|INSERT_AFTER",
                      "targetShotId": "shot_xxx",
                      "dialogue": "「补齐的台词」",
                      "visualPrompt": "仅在 INSERT_AFTER 或原画面为空时填写中文画面描述",
                      "narration": "",
                      "characterIds": ["char_id"]
                    }
                  ]
                }
            """.trimIndent()

            val userPrompt = """
                项目：《${project.title}》（${project.genre.label}）
                章节：第${episode.episodeNumber}章 ${episode.title}
                角色表：$charCatalog
                现有分镜索引表：
                $compactShotTable

                缺失的原著对白列表（请全部补齐）：
                $missingBlock
            """.trimIndent()

            val body = buildJsonObject {
                put("model", config.modelName.ifBlank { "deepseek-chat" })
                put("temperature", config.temperature.toDouble().coerceIn(0.1, 0.5))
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

            (budgetGate ?: defaultBudgetGate)?.invoke(
                estimateLlmCallCostCny(body.length),
                "原著对白忠实度修复(${config.modelName.ifBlank { "deepseek-chat" }})"
            )
            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val respJson = resp.parsedJson as? JsonObject
                ?: throw AdapterException(resp.code, "忠实度对白修复返回非 JSON 响应", resp.body)
            val rawContent = JsonPathExtractor.firstNonBlank(
                respJson,
                "choices[0].message.content",
                "output.text"
            )
            val payload = extractJsonPayload(rawContent)
            if (payload.isBlank()) {
                return buildDeterministicFidelityPatches(
                    episode = episode,
                    orderedShots = orderedShots,
                    missingDialogues = cleanMissing,
                    characters = characters,
                    scenes = scenes,
                    lockedShotIds = lockedShotIds
                )
            }

            val parsedPatches = runCatching {
                if (payload.trimStart().startsWith("[")) {
                    lenientJson.decodeFromString<List<FidelityDialoguePatch>>(payload)
                } else {
                    lenientJson.decodeFromString<FidelityDialoguePatchEnvelope>(payload).patches
                }
            }.getOrNull().orEmpty()

            val sanitized = sanitizeFidelityPatches(
                rawPatches = parsedPatches,
                orderedShots = orderedShots,
                characters = characters,
                lockedShotIds = lockedShotIds
            )
            if (sanitized.isEmpty()) {
                buildDeterministicFidelityPatches(
                    episode = episode,
                    orderedShots = orderedShots,
                    missingDialogues = cleanMissing,
                    characters = characters,
                    scenes = scenes,
                    lockedShotIds = lockedShotIds
                )
            } else {
                sanitized
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (be: BudgetExceededException) {
            throw be
        } catch (_: Exception) {
            buildDeterministicFidelityPatches(
                episode = episode,
                orderedShots = orderedShots,
                missingDialogues = cleanMissing,
                characters = characters,
                scenes = scenes,
                lockedShotIds = lockedShotIds
            )
        }
    }

    private fun sanitizeFidelityPatches(
        rawPatches: List<FidelityDialoguePatch>,
        orderedShots: List<StoryboardShot>,
        characters: List<CharacterAsset>,
        lockedShotIds: Set<String>
    ): List<FidelityDialoguePatch> {
        val validShotIds = orderedShots.map { it.id }.toSet()
        val validCharIds = characters.map { it.id }.toSet()
        val charIdByName = characters
            .filter { it.name.trim().isNotEmpty() }
            .associate { it.name.trim().lowercase() to it.id }
        val fallbackAnchorId = orderedShots.lastOrNull { it.id !in lockedShotIds }?.id
            ?: orderedShots.lastOrNull()?.id
            ?: ""

        return rawPatches.mapNotNull { patch ->
            val cleanDialogue = patch.dialogue.trim()
            if (cleanDialogue.isEmpty()) return@mapNotNull null

            val rawAction = patch.action.trim().uppercase()
            var action = if (rawAction == "UPDATE_SHOT") "UPDATE_SHOT" else "INSERT_AFTER"
            var targetId = patch.targetShotId.trim()

            if (action == "UPDATE_SHOT") {
                if (targetId !in validShotIds || targetId in lockedShotIds) {
                    action = "INSERT_AFTER"
                    if (targetId !in validShotIds) {
                        targetId = fallbackAnchorId
                    }
                }
            } else if (targetId.isNotEmpty() && targetId !in validShotIds) {
                targetId = fallbackAnchorId
            }

            val resolvedCharIds = patch.characterIds
                .mapNotNull { raw ->
                    val token = raw.trim()
                    when {
                        token in validCharIds -> token
                        else -> charIdByName[token.lowercase()]
                    }
                }
                .distinct()

            FidelityDialoguePatch(
                action = action,
                targetShotId = targetId,
                dialogue = cleanDialogue,
                visualPrompt = patch.visualPrompt.trim(),
                narration = patch.narration.trim(),
                characterIds = resolvedCharIds
            )
        }
    }

    internal fun buildDeterministicFidelityPatches(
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
        val fallbackSceneName = defaultAnchorShot?.sceneId
            ?.takeIf { it.isNotBlank() }
            ?.let { sid -> scenes.firstOrNull { it.id == sid }?.name }
            ?: scenes.firstOrNull()?.name.orEmpty()
        val sourceText = episode.sourceNovelText.ifBlank { episode.synopsis }

        val patches = mutableListOf<FidelityDialoguePatch>()
        for (rawLine in missingDialogues) {
            val cleanLine = rawLine.trim()
            if (cleanLine.isEmpty()) continue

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

            val reusableShot = emptyDialogueUnlocked.removeFirstOrNull()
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
                val anchorId = defaultAnchorShot?.id.orEmpty()
                val speakerNames = inferredCharIds
                    .mapNotNull { cid -> characters.firstOrNull { it.id == cid }?.name?.trim() }
                    .joinToString("、")
                val visualParts = buildList {
                    add(if (speakerNames.isNotEmpty()) "${speakerNames}情绪特写镜头，神情凝重说出关键台词" else "人物情绪特写镜头，目光锐利说出关键台词")
                    if (fallbackSceneName.isNotEmpty()) {
                        add("场景：$fallbackSceneName")
                    }
                    add("自然电影光影，延续前后镜头轴线")
                }
                val resolvedChars = inferredCharIds.ifEmpty {
                    defaultAnchorShot?.characterIds.orEmpty()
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

    private fun inferCharactersForDialogue(
        dialogue: String,
        sourceNovelText: String,
        characters: List<CharacterAsset>
    ): List<String> {
        if (characters.isEmpty()) return emptyList()
        val matched = linkedSetOf<String>()
        for (character in characters) {
            val name = character.name.trim()
            if (name.isNotEmpty() && dialogue.contains(name)) {
                matched.add(character.id)
            }
        }
        if (sourceNovelText.isNotBlank()) {
            val idx = sourceNovelText.indexOf(dialogue)
            if (idx >= 0) {
                val start = (idx - 24).coerceAtLeast(0)
                val end = (idx + dialogue.length + 24).coerceAtMost(sourceNovelText.length)
                val contextWindow = sourceNovelText.substring(start, end)
                for (character in characters) {
                    val name = character.name.trim()
                    if (name.isNotEmpty() && contextWindow.contains(name)) {
                        matched.add(character.id)
                    }
                }
            }
        }
        return matched.toList()
    }

    companion object {
        private const val NOVEL_ADAPTATION_MIN_LENGTH = 120
        private const val MAX_REMOTE_NOVEL_CHARS = 24_000
        private const val MAX_STORY_BIBLE_SAMPLE_CHARS = 8_000
        private val THINK_BLOCK_REGEX = Regex("""<think\b[^>]*>[\s\S]*?</think>""", RegexOption.IGNORE_CASE)
        private val CHARACTER_NAME_DELIMITER_REGEX = Regex("""[,，、/|+&;；\s()（）\[\]【】]+""")
        private val LOCAL_BIBLE_STOPWORDS = setOf(
            "忽然", "突然", "顿时", "此时", "此刻", "片刻", "众人", "所有人", "人们", "大家",
            "声音", "目光", "脸色", "嘴角", "眉头", "眼神", "脚步", "身影", "话音", "空气"
        )
        internal const val LONG_CHAPTER_CHUNK_THRESHOLD = 3200
        internal const val DEFAULT_LONG_CHAPTER_CHUNK_CHARS = 2800
        private val DEFAULT_CHARACTER_COLORS = listOf(
            0xFFFFB800L,
            0xFFEC4899L,
            0xFF06B6D4L,
            0xFF8B5CF6L,
            0xFFEA580CL
        )
    }
}
