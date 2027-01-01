package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.extractScriptFinishReason
import com.huangguo.drama.domain.NovelQuotes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private val filterReasons = setOf(
    "content_filter", "content_filtered", "content_policy_violation", "safety", "blocklist",
    "prohibited_content", "recitation", "image_safety", "spii", "sensitive_word", "responsibleaipolicyviolation"
)

internal fun isScriptBlockedReason(reason: String) = reason.lowercase() in filterReasons || reason.equals("refusal", true)

fun JsonObject.hasRefusal(): Boolean =
    !(get("refusal") as? JsonPrimitive)?.contentOrNull.isNullOrBlank() ||
        (get("content") as? JsonArray)?.any { block ->
            ((block as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "refusal"
        } == true

/** Check envelope fields before interpreting an empty answer or repairing partial JSON. */
internal fun checkScriptResponse(response: HttpCallResult, protocol: ScriptChatProtocol) {
    val json = response.parsedJson as? JsonObject
    val errorValue = json?.get("error")
    val errorMessage = when (errorValue) {
        is JsonObject -> errorValue["message"] as? JsonPrimitive
        is JsonPrimitive -> errorValue
        else -> json?.get("message") as? JsonPrimitive
    }?.contentOrNull ?: if (json == null) response.body else ""
    require(!policyError.containsMatchIn(errorMessage)) { "服务商已过滤内容，已停止写入" }
    require(!isScriptRefusal(errorMessage)) { "模型拒绝生成，已停止写入" }
    if (json == null) return
    val finish = extractScriptFinishReason(json, protocol).lowercase()
    val error = json["error"] as? JsonObject
    val block = (json["promptFeedback"] as? JsonObject)?.get("blockReason") as? JsonPrimitive
    val codes = listOf(error?.get("code"), error?.get("type"), json["code"]).mapNotNull {
        (it as? JsonPrimitive)?.contentOrNull?.lowercase()
    }
    require(finish !in filterReasons && codes.none { it in filterReasons } &&
        block?.contentOrNull.isNullOrBlank()) { "服务商已过滤内容，已停止写入" }
    val choice = (json["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
    val message = choice?.get("message") as? JsonObject
    require(finish != "refusal" && "refusal" !in codes && !json.hasRefusal() && message?.hasRefusal() != true) {
        "模型拒绝生成，已停止写入"
    }
}

private val policyError = Regex(
    """content[_ -]filter(?:ed)?|content[_ -]policy[_ -]violation|blocked by (?:the )?(?:content policy|safety)|违反.{0,8}内容政策|内容(?:已被|被)?(?:拦截|过滤|审核未通过)""",
    RegexOption.IGNORE_CASE
)

// Inspect the assistant's preamble and visual descriptions, never the novel or dialogue fields.
private val refusalPrefix = Regex(
    """^(?:(?:很?抱歉|对不起|很遗憾)[，,。！!\s]*)?(?:我(?:无法|不能|不可以|不能够)|无法(?:提供|协助|完成|处理|生成))|^(?:(?:I'm sorry|I am sorry|sorry)[,.!\s]*)?I (?:cannot|can't|can’t|am unable to)\b""",
    RegexOption.IGNORE_CASE
)
private val policyRefusal = Regex(
    """(?:抱歉|政策|安全限制|内容审核|对不起|sorry|policy)[\s\S]{0,160}?(?:无法|不能|不予|拒绝|cannot|can't|can’t|unable to)""",
    RegexOption.IGNORE_CASE
)

internal fun isScriptRefusal(text: String): Boolean {
    val preamble = text.substringBefore('{').trimStart()
    return refusalPrefix.containsMatchIn(preamble) || policyRefusal.containsMatchIn(preamble)
}

internal fun isVisualRefusal(text: String): Boolean =
    isScriptRefusal(text) && isScriptRefusal(NovelQuotes.withoutDialogue(text, " "))

/**
 * 顶通节奏改编允许零台词静音呼吸格，模型按精简 JSON 省略空 dialogue/narration 键时补为 ""
 * （Kotlin 数据类默认值同样是空字符串）；显式写 null 或非字符串值仍保留给 checkStoryboardPayload 拦截。
 */
internal fun normalizeStoryboardTextFields(root: JsonObject, fillMissingTextFields: Boolean): JsonObject {
    val episodes = root["episodes"] as? JsonArray ?: return root
    if (!fillMissingTextFields) return root
    return buildJsonObject {
        root.forEach { (key, value) ->
            if (key != "episodes") {
                put(key, value)
            } else {
                put(key, JsonArray(episodes.map episodeItem@ { epEl ->
                    val ep = epEl as? JsonObject ?: return@episodeItem epEl
                    val shots = ep["shots"] as? JsonArray ?: return@episodeItem epEl
                    buildJsonObject {
                        ep.forEach { (epKey, epValue) ->
                            if (epKey != "shots") {
                                put(epKey, epValue)
                            } else {
                                put(epKey, JsonArray(shots.map shotItem@ { shotEl ->
                                    val shot = shotEl as? JsonObject ?: return@shotItem shotEl
                                    val missingDialogue = "dialogue" !in shot
                                    val missingNarration = "narration" !in shot
                                    if (!missingDialogue && !missingNarration) return@shotItem shotEl
                                    buildJsonObject {
                                        shot.forEach { (shotKey, shotValue) -> put(shotKey, shotValue) }
                                        if (missingDialogue) put("dialogue", "")
                                        if (missingNarration) put("narration", "")
                                    }
                                }))
                            }
                        }
                    }
                }))
            }
        }
    }
}

internal fun checkStoryboardPayload(root: JsonObject, creative: Boolean) {
    require(!root.hasRefusal()) { "模型拒绝生成，已停止写入" }
    for (episode in (root["episodes"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
        require(!episode.hasRefusal()) { "模型拒绝生成，已停止写入" }
        for (shot in (episode["shots"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()) {
            require(!shot.hasRefusal()) { "模型拒绝生成，已停止写入" }
            if (creative) {
                require((shot["dialogue"] as? JsonPrimitive)?.isString == true &&
                    (shot["narration"] as? JsonPrimitive)?.isString == true) {
                    "创意改编每镜必须明确提供对白与旁白字段，无文字时请使用空字符串"
                }
            }
        }
    }
}
