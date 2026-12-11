package com.huangguo.drama.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

data class AgentLlmToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String
)

data class AgentLlmMessage(
    val role: String,
    val content: String? = null,
    val toolCalls: List<AgentLlmToolCall> = emptyList(),
    val toolCallId: String? = null,
    val name: String? = null
)

data class AgentLlmTurnResult(
    val content: String,
    val reasoningContent: String = "",
    val toolCalls: List<AgentLlmToolCall> = emptyList(),
    val finishReason: String = ""
)

data class VisionInspectionResult(
    val passed: Boolean,
    val score: Int,
    val summary: String,
    val issues: List<String> = emptyList(),
    val rawResponse: String = ""
)

/**
 * 可注入的大模型后端接口，便于在单测中确定性地驱动多步 ReAct 工具循环、审批暂停与恢复。
 */
interface AgentLlmBackend {
    suspend fun completeWithTools(
        profile: AgentModelProfile,
        apiKey: String,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): AgentLlmTurnResult

    suspend fun inspectImageWithVision(
        profile: AgentModelProfile,
        apiKey: String,
        imageFile: File,
        expectedDescription: String
    ): VisionInspectionResult
}

/**
 * OpenAI 兼容 Function Calling + 多模态 Vision 质检客户端。
 * 内置 429 / 5xx 指数退避 + 抖动重试。
 */
class NovelAgentClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val json: Json = defaultJson(),
    private val maxRetries: Int = 3,
    private val baseRetryDelayMs: Long = 800L
) : AgentLlmBackend {

    override suspend fun completeWithTools(
        profile: AgentModelProfile,
        apiKey: String,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): AgentLlmTurnResult {
        val endpoint = resolveChatCompletionsEndpoint(profile.baseUrl)
        val payload = buildJsonObject {
            put("model", profile.modelName.trim())
            put("temperature", profile.temperature.coerceIn(0.0, 2.0))
            if (profile.maxTokens > 0) {
                put("max_tokens", profile.maxTokens)
            }
            put(
                "messages",
                buildJsonArray {
                    messages.forEach { msg ->
                        add(encodeMessage(msg))
                    }
                }
            )
            if (tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        tools.forEach { spec ->
                            add(encodeToolSpec(spec))
                        }
                    }
                )
                put("tool_choice", "auto")
            }
        }

        val responseText = executePostWithRetry(
            endpoint = endpoint,
            apiKey = apiKey,
            bodyJson = payload.toString(),
            timeoutSec = profile.timeoutSec
        )
        return parseTurnResult(responseText)
    }

    override suspend fun inspectImageWithVision(
        profile: AgentModelProfile,
        apiKey: String,
        imageFile: File,
        expectedDescription: String
    ): VisionInspectionResult {
        if (!imageFile.exists() || !imageFile.isFile || imageFile.length() <= 0L) {
            return VisionInspectionResult(
                passed = false,
                score = 0,
                summary = "待检图片不存在或为空: ${imageFile.absolutePath}",
                issues = listOf("图片文件缺失")
            )
        }

        val bytes = withContext(Dispatchers.IO) { imageFile.readBytes() }
        val mimeType = detectImageMimeType(imageFile)
        val dataUrl = "data:$mimeType;base64,${Base64.getEncoder().encodeToString(bytes)}"
        val endpoint = resolveChatCompletionsEndpoint(profile.baseUrl)

        val promptText = buildString {
            appendLine("你是专业影视美术与视觉一致性审核导演。请根据预期描述严格检查这张图片：")
            appendLine("预期描述：$expectedDescription")
            appendLine("检查维度：1) 人物外貌/服装/场景是否忠实原著与预期描述；2) 是否具备真人写实电影质感、无明显畸变/多余手指/乱码文字/水印；3) 构图与光影是否合理。")
            appendLine("请仅输出严格 JSON 对象，不要包含额外解释：")
            append("""{"passed": true, "score": 88, "summary": "一句话总结", "issues": ["问题1"]}""")
        }

        val payload = buildJsonObject {
            put("model", profile.modelName.trim())
            put("temperature", 0.1)
            put("max_tokens", min(profile.maxTokens.coerceAtLeast(512), 2048))
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "text")
                                            put("text", promptText)
                                        }
                                    )
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject {
                                                    put("url", dataUrl)
                                                }
                                            )
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }

        val responseText = executePostWithRetry(
            endpoint = endpoint,
            apiKey = apiKey,
            bodyJson = payload.toString(),
            timeoutSec = profile.timeoutSec
        )
        val turn = parseTurnResult(responseText)
        return parseVisionInspectionResult(turn.content)
    }

    private suspend fun executePostWithRetry(
        endpoint: String,
        apiKey: String,
        bodyJson: String,
        timeoutSec: Int
    ): String = withContext(Dispatchers.IO) {
        val effectiveTimeout = timeoutSec.coerceIn(15, 600).toLong()
        val client = if (httpClient.readTimeoutMillis.toLong() == effectiveTimeout * 1000L) {
            httpClient
        } else {
            httpClient.newBuilder()
                .readTimeout(effectiveTimeout, TimeUnit.SECONDS)
                .writeTimeout(effectiveTimeout, TimeUnit.SECONDS)
                .callTimeout(effectiveTimeout + 30L, TimeUnit.SECONDS)
                .build()
        }

        var lastError: Throwable? = null
        val totalAttempts = (maxRetries.coerceAtLeast(0)) + 1
        for (attempt in 0 until totalAttempts) {
            try {
                val requestBuilder = Request.Builder()
                    .url(endpoint)
                    .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")

                val trimmedKey = apiKey.trim()
                if (trimmedKey.isNotEmpty()) {
                    requestBuilder.header("Authorization", "Bearer $trimmedKey")
                }

                client.newCall(requestBuilder.build()).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        return@withContext rawBody
                    }

                    val isRetryable = response.code == 429 || response.code in 500..599
                    val errorDetail = extractApiErrorMessage(rawBody)
                        .ifBlank { "HTTP ${response.code}: ${rawBody.take(300)}" }

                    if (isRetryable && attempt < totalAttempts - 1) {
                        val retryAfterSec = response.header("Retry-After")?.trim()?.toLongOrNull()
                        val delayMs = computeBackoffDelayMs(attempt, retryAfterSec)
                        delay(delayMs)
                        lastError = IOException("LLM 请求限流/服务繁忙 (HTTP ${response.code}): $errorDetail")
                    } else {
                        throw IOException("LLM 请求失败 (HTTP ${response.code}): $errorDetail")
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (ioe: IOException) {
                lastError = ioe
                if (attempt < totalAttempts - 1) {
                    delay(computeBackoffDelayMs(attempt, retryAfterSeconds = null))
                } else {
                    throw ioe
                }
            }
        }
        throw lastError ?: IOException("LLM 请求失败")
    }

    private fun computeBackoffDelayMs(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            return (retryAfterSeconds * 1000L).coerceAtMost(30_000L)
        }
        val exp = baseRetryDelayMs * 2.0.pow(attempt.toDouble()).toLong()
        val jitter = Random.nextLong(100L, 450L)
        return (exp + jitter).coerceAtMost(20_000L)
    }

    private fun encodeMessage(msg: AgentLlmMessage): JsonObject = buildJsonObject {
        put("role", msg.role)
        if (msg.content != null) {
            put("content", msg.content)
        } else if (msg.toolCalls.isEmpty()) {
            put("content", "")
        }
        if (msg.toolCalls.isNotEmpty()) {
            put(
                "tool_calls",
                buildJsonArray {
                    msg.toolCalls.forEach { call ->
                        add(
                            buildJsonObject {
                                put("id", call.id)
                                put("type", "function")
                                put(
                                    "function",
                                    buildJsonObject {
                                        put("name", call.name)
                                        put("arguments", call.argumentsJson.ifBlank { "{}" })
                                    }
                                )
                            }
                        )
                    }
                }
            )
        }
        if (!msg.toolCallId.isNullOrBlank()) {
            put("tool_call_id", msg.toolCallId)
        }
        if (!msg.name.isNullOrBlank()) {
            put("name", msg.name)
        }
    }

    private fun encodeToolSpec(spec: AgentToolSpec): JsonObject {
        val parametersElement: JsonElement = runCatching {
            json.parseToJsonElement(spec.parametersSchemaJson)
        }.getOrElse {
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {})
            }
        }
        return buildJsonObject {
            put("type", "function")
            put(
                "function",
                buildJsonObject {
                    put("name", spec.name)
                    put("description", spec.description)
                    put("parameters", parametersElement)
                }
            )
        }
    }

    internal fun parseTurnResult(rawResponse: String): AgentLlmTurnResult {
        val root = json.parseToJsonElement(rawResponse).jsonObject
        val choices = root["choices"]?.jsonArray
            ?: throw IOException("LLM 响应缺少 choices 字段: ${rawResponse.take(300)}")
        if (choices.isEmpty()) {
            throw IOException("LLM 响应 choices 为空")
        }
        val firstChoice = choices[0].jsonObject
        val finishReason = firstChoice["finish_reason"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val messageObj = firstChoice["message"]?.jsonObject
            ?: throw IOException("LLM 响应缺少 message 对象")

        val content = extractContentText(messageObj["content"])
        val reasoningContent = messageObj["reasoning_content"]?.jsonPrimitive?.contentOrNull
            ?: messageObj["reasoning"]?.jsonPrimitive?.contentOrNull
            ?: ""

        val toolCalls = parseToolCalls(messageObj["tool_calls"])
        return AgentLlmTurnResult(
            content = content,
            reasoningContent = reasoningContent,
            toolCalls = toolCalls,
            finishReason = finishReason
        )
    }

    private fun extractContentText(element: JsonElement?): String {
        if (element == null) return ""
        return when (element) {
            is JsonPrimitive -> element.contentOrNull.orEmpty()
            is JsonArray -> element.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                obj["text"]?.jsonPrimitive?.contentOrNull
            }.joinToString("\n")
            else -> ""
        }
    }

    private fun parseToolCalls(element: JsonElement?): List<AgentLlmToolCall> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapIndexedNotNull { idx, item ->
            val obj = item as? JsonObject ?: return@mapIndexedNotNull null
            val fn = obj["function"] as? JsonObject ?: return@mapIndexedNotNull null
            val name = fn["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (name.isEmpty()) return@mapIndexedNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()
                .orEmpty()
                .ifBlank { "call_${System.currentTimeMillis()}_$idx" }
            val argsElement = fn["arguments"]
            val argsJson = when (argsElement) {
                is JsonPrimitive -> argsElement.contentOrNull.orEmpty().ifBlank { "{}" }
                is JsonObject -> argsElement.toString()
                else -> "{}"
            }
            AgentLlmToolCall(id = id, name = name, argumentsJson = argsJson)
        }
    }

    internal fun parseVisionInspectionResult(rawContent: String): VisionInspectionResult {
        val cleaned = stripMarkdownCodeFences(rawContent).trim()
        val jsonBlock = extractFirstJsonObject(cleaned)
        if (jsonBlock != null) {
            val parsed = runCatching { json.parseToJsonElement(jsonBlock).jsonObject }.getOrNull()
            if (parsed != null) {
                val score = (parsed["score"]?.jsonPrimitive?.intOrNull ?: 80).coerceIn(0, 100)
                val passed = parsed["passed"]?.jsonPrimitive?.booleanOrNull ?: (score >= 70)
                val summary = parsed["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    .ifBlank { if (passed) "视觉质检通过" else "视觉质检发现一致性问题" }
                val issues = (parsed["issues"] as? JsonArray)?.mapNotNull {
                    it.jsonPrimitive.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() }
                }.orEmpty()
                return VisionInspectionResult(
                    passed = passed,
                    score = score,
                    summary = summary,
                    issues = issues,
                    rawResponse = rawContent
                )
            }
        }
        val lower = cleaned.lowercase(Locale.ROOT)
        val heuristicPassed = !lower.contains("不通过") && !lower.contains("严重畸变") && !lower.contains("failed")
        return VisionInspectionResult(
            passed = heuristicPassed,
            score = if (heuristicPassed) 78 else 50,
            summary = cleaned.take(240).ifBlank { "视觉质检完成" },
            issues = if (heuristicPassed) emptyList() else listOf(cleaned.take(160)),
            rawResponse = rawContent
        )
    }

    private fun extractApiErrorMessage(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return runCatching {
            val obj = json.parseToJsonElement(rawBody).jsonObject
            val errObj = obj["error"] as? JsonObject
            errObj?.get("message")?.jsonPrimitive?.contentOrNull
                ?: obj["message"]?.jsonPrimitive?.contentOrNull
                ?: ""
        }.getOrDefault("")
    }

    private fun stripMarkdownCodeFences(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewLine = trimmed.indexOf('\n')
        if (firstNewLine < 0) return trimmed.removePrefix("```").removeSuffix("```").trim()
        val withoutOpen = trimmed.substring(firstNewLine + 1)
        val closeIdx = withoutOpen.lastIndexOf("```")
        return if (closeIdx >= 0) withoutOpen.substring(0, closeIdx).trim() else withoutOpen.trim()
    }

    private fun extractFirstJsonObject(text: String): String? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun resolveChatCompletionsEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/chat/completions") -> trimmed
            else -> "$trimmed/chat/completions"
        }
    }

    private fun detectImageMimeType(file: File): String {
        return when (file.extension.lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(150, TimeUnit.SECONDS)
            .build()

        fun defaultJson(): Json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            coerceInputValues = true
        }
    }
}
