package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.agent.extractScriptFinishReason
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private val filterReasons = setOf(
    "content_filter", "content_filtered", "content_policy_violation", "safety", "blocklist",
    "prohibited_content", "recitation", "image_safety", "spii", "sensitive_word", "responsibleaipolicyviolation"
)

internal fun isScriptBlockedReason(reason: String) = reason.lowercase() in filterReasons || reason.equals("refusal", true)

internal fun JsonObject.hasRefusal(): Boolean =
    !(get("refusal") as? JsonPrimitive)?.contentOrNull.isNullOrBlank() ||
        (get("content") as? JsonArray)?.any { block ->
            ((block as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "refusal"
        } == true

/** Check envelope fields before interpreting an empty answer or repairing partial JSON. */
internal fun checkScriptResponse(json: JsonObject, protocol: ScriptChatProtocol) {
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

// Only recognize a refusal at the start of the assistant's answer. A novel may itself contain these words.
private val refusalPrefix = Regex(
    """^(?:(?:很?抱歉|对不起|很遗憾)[，,。！!\s]*)?(?:我(?:无法|不能|不可以|不能够)|无法(?:提供|协助|完成|处理|生成))|^(?:(?:I'm sorry|I am sorry|sorry)[,.!\s]*)?I (?:cannot|can't|can’t|am unable to)\b""",
    RegexOption.IGNORE_CASE
)

internal fun isScriptRefusal(text: String) = refusalPrefix.containsMatchIn(text.trimStart())
