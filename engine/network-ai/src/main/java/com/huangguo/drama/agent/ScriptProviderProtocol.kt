package com.huangguo.drama.agent

import com.huangguo.drama.data.remote.JsonPathExtractor
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Wire protocol actually used for a script-generation request.
 *
 * The script pipeline always builds an OpenAI-shaped request body (see
 * `LlmScriptGenerator.scriptRequestBody`, whose public output is part of the app test contract).
 * Before this file the body was posted verbatim to `/chat/completions`, so a slot bound to an
 * Anthropic or Gemini profile would have received an OpenAI payload it cannot parse. These helpers
 * translate the OpenAI-shaped body and the response back for the two native protocols; the
 * OpenAI-compatible path is byte-for-byte unchanged.
 */
enum class ScriptChatProtocol { OPENAI, ANTHROPIC, GEMINI }

internal fun scriptChatProtocol(kind: AgentProviderKind): ScriptChatProtocol = when (kind) {
    AgentProviderKind.ANTHROPIC -> ScriptChatProtocol.ANTHROPIC
    AgentProviderKind.GEMINI -> ScriptChatProtocol.GEMINI
    else -> ScriptChatProtocol.OPENAI
}

const val ANTHROPIC_API_VERSION = "2023-06-01"
internal const val DEFAULT_ANTHROPIC_MAX_TOKENS = 4096
internal const val DEFAULT_GEMINI_MAX_TOKENS = 16_384
internal const val MAX_GEMINI_OUTPUT_TOKENS = 65_536
private val GEMINI_SAFETY_CATEGORIES = listOf(
    "HARM_CATEGORY_HARASSMENT",
    "HARM_CATEGORY_HATE_SPEECH",
    "HARM_CATEGORY_SEXUALLY_EXPLICIT",
    "HARM_CATEGORY_DANGEROUS_CONTENT"
)

fun resolveProviderEndpointWithPath(baseUrl: String, transformPath: (String) -> String): String {
    val trimmed = baseUrl.trim()
    val parsed = trimmed.toHttpUrlOrNull()
    if (parsed != null) {
        val cleanPath = parsed.encodedPath.trimEnd('/')
        val updatedPath = transformPath(cleanPath).let { if (it.startsWith("/")) it else "/$it" }
        return parsed.newBuilder().encodedPath(updatedPath).build().toString()
    }
    return transformPath(trimmed.trimEnd('/'))
}

fun anthropicMessagesEndpoint(baseUrl: String): String = resolveProviderEndpointWithPath(baseUrl) { path ->
    when {
        path.endsWith("/v1/messages", ignoreCase = true) -> path
        path.endsWith("/messages", ignoreCase = true) -> path
        path.endsWith("/v1", ignoreCase = true) -> "$path/messages"
        else -> "$path/v1/messages"
    }
}

fun geminiGenerateContentEndpoint(baseUrl: String, modelName: String): String {
    val cleanModel = modelName.trim().removePrefix("models/")
    return resolveProviderEndpointWithPath(baseUrl) { path ->
        when {
            path.contains(":generateContent", ignoreCase = true) -> path
            path.contains(":streamGenerateContent", ignoreCase = true) -> path
            path.endsWith("/models", ignoreCase = true) -> "$path/$cleanModel:generateContent"
            path.contains("/models/", ignoreCase = true) -> "$path:generateContent"
            path.endsWith("/v1beta", ignoreCase = true) || path.endsWith("/v1", ignoreCase = true) ->
                "$path/models/$cleanModel:generateContent"
            else -> "$path/v1beta/models/$cleanModel:generateContent"
        }
    }
}

fun geminiStreamGenerateContentEndpoint(endpointOrBaseUrl: String, modelName: String = ""): String {
    val base = if (endpointOrBaseUrl.contains(":generateContent", ignoreCase = true) ||
        endpointOrBaseUrl.contains(":streamGenerateContent", ignoreCase = true)
    ) {
        endpointOrBaseUrl
    } else {
        geminiGenerateContentEndpoint(endpointOrBaseUrl, modelName)
    }
    val parsed = base.trim().toHttpUrlOrNull()
    if (parsed != null) {
        val updatedPath = parsed.encodedPath.replace(":generateContent", ":streamGenerateContent", ignoreCase = true)
        return parsed.newBuilder()
            .encodedPath(updatedPath)
            .setQueryParameter("alt", "sse")
            .build()
            .toString()
    }
    val replaced = base.replace(":generateContent", ":streamGenerateContent", ignoreCase = true)
    return when {
        replaced.contains("alt=sse", ignoreCase = true) -> replaced
        replaced.contains("?") -> "$replaced&alt=sse"
        else -> "$replaced?alt=sse"
    }
}

/**
 * Auth headers for a script request.
 *
 * The OpenAI-compatible branch must stay identical to the historical
 * `mapOf("Authorization" to "Bearer ${apiKey.trim()}")` (header sent even for a blank key) so the
 * checkpoint resume keys and existing app tests keep matching.
 */
internal fun scriptProviderAuthHeaders(protocol: ScriptChatProtocol, apiKey: String): Map<String, String> {
    val trimmedKey = apiKey.trim()
    return when (protocol) {
        ScriptChatProtocol.OPENAI -> mapOf("Authorization" to "Bearer $trimmedKey")
        ScriptChatProtocol.ANTHROPIC -> buildMap {
            put("anthropic-version", ANTHROPIC_API_VERSION)
            if (trimmedKey.isNotEmpty()) put("x-api-key", trimmedKey)
        }
        ScriptChatProtocol.GEMINI ->
            if (trimmedKey.isNotEmpty()) mapOf("x-goog-api-key" to trimmedKey) else emptyMap()
    }
}

private fun JsonElement?.asObjectOrNull(): JsonObject? = this as? JsonObject

private fun JsonElement?.asArrayOrNull(): JsonArray? = this as? JsonArray

private fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

/** Text of an OpenAI-shaped message `content` (string, or a parts array holding text parts). */
private fun messageText(content: JsonElement?): String = when (content) {
    null -> ""
    is JsonPrimitive -> content.contentOrNull.orEmpty()
    is JsonArray -> content.mapNotNull { part ->
        val obj = part.asObjectOrNull()
        obj?.get("text").asStringOrNull() ?: part.asStringOrNull()
    }.joinToString("\n")
    else -> content.toString()
}

/**
 * Converts an OpenAI-shaped script request body to the wire body of [protocol].
 *
 * The OpenAI-compatible branch returns the receiver unchanged so nothing is re-parsed or
 * re-serialized on the default path.
 */
internal fun JsonObject.toScriptProtocolBody(
    protocol: ScriptChatProtocol,
    profile: AgentModelProfile?
): JsonObject {
    if (protocol == ScriptChatProtocol.OPENAI) return this

    val messages = this["messages"].asArrayOrNull().orEmpty()
    val systemParts = mutableListOf<String>()
    val merged = mutableListOf<Pair<String, MutableList<JsonObject>>>()

    fun append(role: String, block: JsonObject) {
        val last = merged.lastOrNull()
        if (last != null && last.first == role) {
            last.second.add(block)
        } else {
            merged.add(role to mutableListOf(block))
        }
    }

    messages.forEach { element ->
        val obj = element.asObjectOrNull() ?: return@forEach
        val role = obj["role"].asStringOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val text = messageText(obj["content"])
        if (role == "system") {
            if (text.isNotBlank()) systemParts.add(text.trim())
            return@forEach
        }
        if (text.isEmpty()) return@forEach
        val targetRole = if (role == "assistant") "assistant" else "user"
        if (protocol == ScriptChatProtocol.ANTHROPIC) {
            append(targetRole, buildJsonObject {
                put("type", "text")
                put("text", text)
            })
        } else {
            append(targetRole, buildJsonObject { put("text", text) })
        }
    }

    if (merged.isEmpty()) {
        throw IllegalStateException("编剧请求缺少可发送的对话内容，已拒绝按错误协议发送")
    }

    val model = this["model"].asStringOrNull()?.trim().orEmpty()
    val requestedMaxTokens = (this["max_tokens"] as? JsonPrimitive)?.intOrNull
        ?: (this["max_completion_tokens"] as? JsonPrimitive)?.intOrNull
        ?: 0
    val requestedTemperature = (this["temperature"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        ?: profile?.temperature
    val thinkingBudget = profile?.takeIf { it.thinkingEnabled }?.thinkingEffort?.budgetTokens

    return when (protocol) {
        ScriptChatProtocol.OPENAI -> this
        ScriptChatProtocol.ANTHROPIC -> buildJsonObject {
            if (model.isNotEmpty()) put("model", model)
            val limit = anthropicOutputLimit(requestedMaxTokens, thinkingBudget)
            put("max_tokens", limit)
            if (thinkingBudget != null) {
                put("thinking", buildJsonObject {
                    put("type", "enabled")
                    put("budget_tokens", thinkingBudget)
                })
            } else {
                put("temperature", (requestedTemperature ?: 0.2).coerceIn(0.0, 1.0))
            }
            if (systemParts.isNotEmpty()) put("system", systemParts.joinToString("\n\n"))
            put("messages", buildJsonArray {
                merged.forEach { (role, blocks) ->
                    add(buildJsonObject {
                        put("role", role)
                        put("content", buildJsonArray { blocks.forEach { add(it) } })
                    })
                }
            })
        }
        ScriptChatProtocol.GEMINI -> buildJsonObject {
            if (systemParts.isNotEmpty()) {
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        systemParts.forEach { text ->
                            add(buildJsonObject { put("text", text) })
                        }
                    })
                })
            }
            put("contents", buildJsonArray {
                merged.forEach { (role, parts) ->
                    add(buildJsonObject {
                        put("role", if (role == "assistant") "model" else "user")
                        put("parts", buildJsonArray { parts.forEach { add(it) } })
                    })
                }
            })
            put("generationConfig", buildJsonObject {
                put("temperature", (requestedTemperature ?: 0.2).coerceIn(0.0, 2.0))
                val limit = geminiOutputLimit(requestedMaxTokens, thinkingBudget)
                if (limit > 0) put("maxOutputTokens", limit)
                if (thinkingBudget != null) {
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", false)
                        put("thinkingBudget", thinkingBudget)
                    })
                }
            })
            put("safetySettings", buildJsonArray {
                GEMINI_SAFETY_CATEGORIES.forEach { category ->
                    add(buildJsonObject {
                        put("category", category)
                        put("threshold", "BLOCK_NONE")
                    })
                }
            })
        }
    }
}

/** Assistant text of a script response, without reasoning/thinking blocks. */
internal fun extractScriptResponseText(json: JsonObject, protocol: ScriptChatProtocol): String =
    when (protocol) {
        ScriptChatProtocol.OPENAI -> JsonPathExtractor.firstNonBlank(
            json,
            "choices[0].message.content",
            "output.text"
        )
        ScriptChatProtocol.ANTHROPIC -> {
            val blocks = json["content"].asArrayOrNull().orEmpty()
            blocks.mapNotNull { element ->
                val block = element.asObjectOrNull() ?: return@mapNotNull null
                if (!block["type"].asStringOrNull().equals("text", ignoreCase = true)) return@mapNotNull null
                block["text"].asStringOrNull()?.takeIf { it.isNotEmpty() }
            }.joinToString("\n")
        }
        ScriptChatProtocol.GEMINI -> {
            val firstCandidate = json["candidates"].asArrayOrNull().orEmpty().firstOrNull().asObjectOrNull()
            val parts = firstCandidate?.get("content").asObjectOrNull()?.get("parts").asArrayOrNull().orEmpty()
            parts.mapNotNull { element ->
                val part = element.asObjectOrNull() ?: return@mapNotNull null
                val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
                if (isThought) return@mapNotNull null
                part["text"].asStringOrNull()?.takeIf { it.isNotEmpty() }
            }.joinToString("\n")
        }
    }

/** Finish reason normalized to the OpenAI vocabulary (`length` marks a truncated answer). */
fun extractScriptFinishReason(json: JsonObject, protocol: ScriptChatProtocol): String =
    when (protocol) {
        ScriptChatProtocol.OPENAI -> JsonPathExtractor.firstNonBlank(
            json,
            "choices[0].finish_reason",
            "output.finish_reason"
        ).trim()
        ScriptChatProtocol.ANTHROPIC -> {
            val raw = json["stop_reason"].asStringOrNull()?.trim().orEmpty()
            if (raw.equals("max_tokens", ignoreCase = true)) "length" else raw
        }
        ScriptChatProtocol.GEMINI -> {
            val firstCandidate = json["candidates"].asArrayOrNull().orEmpty().firstOrNull().asObjectOrNull()
            val raw = firstCandidate?.get("finishReason").asStringOrNull()?.trim().orEmpty()
            if (raw.equals("MAX_TOKENS", ignoreCase = true)) "length" else raw
        }
    }

// Extended thinking shares max_tokens with the answer. Reserve the normal response allowance.
fun anthropicOutputLimit(requested: Int, budget: Int?): Int {
    if (budget == null && requested > 0) return requested
    val responseAllowance = DEFAULT_ANTHROPIC_MAX_TOKENS
    val minimum = (budget?.toLong()?.plus(responseAllowance) ?: responseAllowance.toLong())
        .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    return maxOf(requested, minimum)
}

/** Gemini thinking tokens share maxOutputTokens with the response text. */
fun geminiOutputLimit(requested: Int, budget: Int?): Int {
    if (budget == null) return requested.coerceIn(0, MAX_GEMINI_OUTPUT_TOKENS)
    val responseAllowance = maxOf(requested, DEFAULT_GEMINI_MAX_TOKENS)
    return (budget.toLong() + responseAllowance.toLong())
        .coerceIn(0L, MAX_GEMINI_OUTPUT_TOKENS.toLong())
        .toInt()
}
