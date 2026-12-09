package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.CameraMovement
import com.huangguo.drama.domain.model.CharacterAsset
import com.huangguo.drama.domain.model.DramaGenre
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

@Serializable
data class GeneratedStoryboardBundle(
    val episodes: List<GeneratedEpisodeItem>
)

@Serializable
data class GeneratedEpisodeItem(
    val episodeNumber: Int,
    val title: String,
    val synopsis: String,
    val hookEnding: String = "",
    val shots: List<GeneratedShotItem>
)

@Serializable
data class GeneratedShotItem(
    val scale: String = "MS",
    val camera: String = "PUSH_IN",
    val characterName: String = "",
    val visualPrompt: String,
    val dialogue: String,
    val emotionMood: String = "强反转",
    val durationSeconds: Int = 5
)

data class ScriptGenerationOutput(
    val episodes: List<Episode>,
    val shots: List<StoryboardShot>,
    val usedRemoteLlm: Boolean,
    val note: String
)

class LlmScriptGenerator(
    private val support: HttpAdapterSupport
) {
    private val lenientJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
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
        storyMemorySummary: String = ""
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
            val charSummary = if (characters.isEmpty()) {
                "主角（青年）、反派（豪门/对手）"
            } else {
                characters.joinToString("；") { "${it.name}(${it.roleTag}): ${it.appearancePrompt}" }
            }

            val systemPrompt = """
                你是一位精通中国竖屏微短剧（红果/黄果短剧风格）的金牌导演与AI分镜编剧。
                要求：黄金3秒强钩子开场、节奏极快、每集末尾有强悬念卡点。
                必须严格只返回纯 JSON，格式如下：
                {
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
            val userPrompt = """
                剧名：《$title》
                题材：${genre.label}
                核心创意/梗概：$premise
                主要角色：$charSummary
                ${memoryBlock}请生成 $episodeCount 集，每集 $shotsPerEpisode 个连续镜头分镜。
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

            val resp = support.postJson(
                url = endpoint,
                bodyJson = body,
                headers = mapOf("Authorization" to "Bearer ${llmConfig.apiKey.trim()}")
            )
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
            }

            val content = JsonPathExtractor.firstNonBlank(
                resp.parsedJson,
                "choices[0].message.content",
                "output.text"
            )
            val cleanedJson = extractJsonPayload(content)
            val bundle = lenientJson.decodeFromString<GeneratedStoryboardBundle>(cleanedJson)
            if (bundle.episodes.isEmpty() || bundle.episodes.all { it.shots.isEmpty() }) {
                throw AdapterException(resp.code, "LLM 返回空分镜列表", resp.body)
            }
            mapBundleToDomain(
                projectId = projectId,
                characters = characters,
                defaultProviderId = defaultProviderId,
                bundle = bundle,
                usedRemote = true,
                note = "已通过 ${llmConfig.modelName} 生成 ${bundle.episodes.size} 集 AI 分镜"
            )
        } catch (ce: CancellationException) {
            throw ce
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

    private fun extractJsonPayload(raw: String): String {
        val trimmed = raw.trim()
        val fenceRegex = Regex("```(?:json)?\\s*([\\s\\S]*?)```")
        val match = fenceRegex.find(trimmed)
        if (match != null) return match.groupValues[1].trim()
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        return if (firstBrace >= 0 && lastBrace > firstBrace) {
            trimmed.substring(firstBrace, lastBrace + 1)
        } else {
            trimmed
        }
    }

    private fun mapBundleToDomain(
        projectId: String,
        characters: List<CharacterAsset>,
        defaultProviderId: String,
        bundle: GeneratedStoryboardBundle,
        usedRemote: Boolean,
        note: String
    ): ScriptGenerationOutput {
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
                    title = epItem.title,
                    synopsis = epItem.synopsis,
                    hookEnding = epItem.hookEnding
                )
            )
            epItem.shots.forEachIndexed { sIdx, sItem ->
                val matchedCharIds = characters.filter {
                    it.name.isNotBlank() &&
                        (sItem.characterName.contains(it.name) || sItem.visualPrompt.contains(it.name))
                }.map { it.id }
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
                        status = ShotStatus.DRAFT
                    )
                )
            }
        }
        return ScriptGenerationOutput(episodes, shots, usedRemote, note)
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
        val leadName = characters.firstOrNull()?.name ?: "主角"
        val foilName = characters.getOrNull(1)?.name ?: "对手"
        val leadId = characters.firstOrNull()?.id
        val foilId = characters.getOrNull(1)?.id

        val beatTemplates = listOf(
            Triple(ShotScale.ECU, CameraMovement.PUSH_IN, "黄金三秒强冲突开场：$premise ，霓虹与高光打在${leadName}冷峻脸庞上"),
            Triple(ShotScale.CU, CameraMovement.ORBIT, "${foilName}当众冷笑挑衅，周围人群目光聚焦，气氛瞬间剑拔弩张"),
            Triple(ShotScale.MS, CameraMovement.PAN_UP, "${leadName}缓缓抬眸释放压迫感，隐藏身份或神秘底牌触发金色光效反转"),
            Triple(ShotScale.WS, CameraMovement.PULL_OUT, "全景爆发名场面：全场震惊失色，${leadName}留下一句悬念金句转身离场")
        )
        val dialogueTemplates = listOf(
            "「记住你刚才说过的每一个字，三分钟后，你会跪着收回去。」",
            "「凭你？也配在$title 的局里和我谈条件？」",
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
                    synopsis = "$premise（第${epIdx}集：冲突升级与身份揭晓）",
                    hookEnding = "镜头定格：神秘来电显示一行绝密编号……"
                )
            )
            for (sIdx in 0 until shotsPerEpisode.coerceIn(2, 6)) {
                val (scale, cam, promptTpl) = beatTemplates[sIdx % beatTemplates.size]
                val charIds = when (sIdx % 3) {
                    0 -> listOfNotNull(leadId)
                    1 -> listOfNotNull(foilId ?: leadId)
                    else -> listOfNotNull(leadId, foilId)
                }
                shots.add(
                    StoryboardShot(
                        id = "shot_${UUID.randomUUID().toString().take(8)}",
                        episodeId = epId,
                        projectId = projectId,
                        shotIndex = sIdx + 1,
                        scale = scale,
                        cameraMovement = cam,
                        characterIds = charIds,
                        visualPrompt = "$promptTpl，${genre.label}风格，9:16竖屏电影级光影",
                        dialogue = dialogueTemplates[sIdx % dialogueTemplates.size],
                        emotionMood = moods[sIdx % moods.size],
                        durationSeconds = 5,
                        providerId = defaultProviderId,
                        status = ShotStatus.DRAFT
                    )
                )
            }
        }
        return ScriptGenerationOutput(episodes, shots, usedRemoteLlm = false, note = note)
    }
}
