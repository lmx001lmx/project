package com.huangguo.drama.agent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.huangguo.drama.data.remote.ModelSubmission
import com.huangguo.drama.data.remote.SecretRedactor
import com.huangguo.drama.data.remote.forModelSubmissions
import com.huangguo.drama.lanOnlyCleartext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * 不可重试的 HTTP 客户端错误（如 400 / 401 / 403 / 404），故意不继承 [IOException] 以避免被退避重试。
 */
class NonRetryableHttpException(
    val statusCode: Int,
    message: String
) : RuntimeException(message)

/** The transport already used its retry allowance; do not start another outer retry loop. */
internal class AgentTransportExhaustedException(message: String) : IOException(message)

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
    val name: String? = null,
    val nativeReplay: AgentNativeReplay? = null
)

data class AgentLlmTurnResult(
    val content: String,
    val reasoningContent: String = "",
    val toolCalls: List<AgentLlmToolCall> = emptyList(),
    val finishReason: String = "",
    val nativeReplay: AgentNativeReplay? = null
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

    suspend fun inspectImage(
        profile: AgentModelProfile,
        apiKey: String,
        imagePath: String,
        expectedDescription: String
    ): VisionInspectionResult = inspectImageWithVision(
        profile = profile,
        apiKey = apiKey,
        imageFile = File(imagePath),
        expectedDescription = expectedDescription
    )
}

/**
 * 多协议（OpenAI 兼容 / Anthropic Claude / Google Gemini）Function Calling + 多模态 Vision 质检客户端。
 * 仅对 429 / 503 限流或过载退避重试。提交结果未知时保留预留，避免重复付费。
 */
class NovelAgentClient(
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val json: Json = defaultJson(),
    private val maxRetries: Int = 3,
    private val baseRetryDelayMs: Long = 800L
) : AgentLlmBackend {
    private val submissionClient = httpClient.forModelSubmissions()

    internal data class EncodedVisionImage(
        val mimeType: String,
        val base64Data: String
    ) {
        fun toDataUrl(): String = "data:$mimeType;base64,$base64Data"
    }

    private data class RawHttpResponse(
        val code: Int,
        val isSuccessful: Boolean,
        val body: String,
        val retryAfterHeader: String?
    )

    override suspend fun completeWithTools(
        profile: AgentModelProfile,
        apiKey: String,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): AgentLlmTurnResult {
        val endpoint = resolveEndpointForProvider(profile)
        val payload = buildChatPayload(profile, messages, tools)
        val headers = buildAuthHeaders(profile.providerKind, apiKey)

        val responseText = executePostWithRetry(endpoint, headers, payload.toString(), profile.timeoutSec)
        return try {
            parseTurnResult(profile.providerKind, responseText)
        } catch (error: IOException) {
            // A malformed success response can still be billable. Stop the outer director retry loop.
            throw AgentTransportExhaustedException(error.message.orEmpty())
        }
    }

    override suspend fun inspectImageWithVision(
        profile: AgentModelProfile,
        apiKey: String,
        imageFile: File,
        expectedDescription: String
    ): VisionInspectionResult = inspectImage(
        profile = profile,
        apiKey = apiKey,
        imagePath = imageFile.absolutePath,
        expectedDescription = expectedDescription
    )

    override suspend fun inspectImage(
        profile: AgentModelProfile,
        apiKey: String,
        imagePath: String,
        expectedDescription: String
    ): VisionInspectionResult {
        val cleanPath = imagePath.trim()
        if (cleanPath.isEmpty()) {
            return VisionInspectionResult(
                passed = false,
                score = 0,
                summary = "待检图片路径为空",
                issues = listOf("图片路径缺失")
            )
        }

        val remoteUrl: String?
        val encodedLocalImage: EncodedVisionImage?
        if (isRemoteHttpUrl(cleanPath)) {
            if (profile.providerKind == AgentProviderKind.GEMINI) {
                remoteUrl = null
                encodedLocalImage = try {
                    downloadVisionImage(cleanPath)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    return VisionInspectionResult(false, 0, "待检图片下载失败、格式不受支持或超过 4MB 体积上限")
                }
            } else {
                remoteUrl = cleanPath
                encodedLocalImage = null
            }
        } else {
            val imageFile = File(cleanPath)
            if (!imageFile.exists() || !imageFile.isFile || imageFile.length() <= 0L) {
                return VisionInspectionResult(
                    passed = false,
                    score = 0,
                    summary = "待检图片不存在或为空: ${imageFile.absolutePath}",
                    issues = listOf("图片文件缺失")
                )
            }
            remoteUrl = null
            encodedLocalImage = try {
                withContext(Dispatchers.IO) {
                    encodeLocalImageSafely(imageFile)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                return VisionInspectionResult(
                    passed = false,
                    score = 0,
                    summary = err.message.orEmpty().ifBlank { "待检图片加载失败或超过安全体积上限" },
                    issues = listOf("图片体积超限或无法安全解码")
                )
            }
        }

        val endpoint = resolveEndpointForProvider(profile)
        val promptText = buildString {
            appendLine("你是专业影视美术与视觉一致性审核导演。请根据预期描述严格检查这张图片：")
            appendLine("预期描述：$expectedDescription")
            appendLine("检查维度：1) 人物外貌/服装/场景是否忠实原著与预期描述；2) 是否具备真人写实电影质感、无明显畸变/多余手指/乱码文字/水印；3) 构图与光影是否合理。")
            appendLine("请仅输出严格 JSON 对象，不要包含额外解释：")
            append("""{"passed": true, "score": 88, "summary": "一句话总结", "issues": ["问题1"]}""")
        }

        val payload = buildVisionPayload(
            profile = profile,
            promptText = promptText,
            remoteImageUrl = remoteUrl,
            encodedLocalImage = encodedLocalImage
        )
        val headers = buildAuthHeaders(profile.providerKind, apiKey)

        val responseText = executePostWithRetry(endpoint, headers, payload.toString(), profile.timeoutSec)
        val turn = parseTurnResult(profile.providerKind, responseText)
        return parseVisionInspectionResult(turn.content)
    }

    internal fun resolveEndpointForProvider(profile: AgentModelProfile): String {
        return when (profile.providerKind) {
            AgentProviderKind.ANTHROPIC -> resolveAnthropicMessagesEndpoint(profile.baseUrl)
            AgentProviderKind.GEMINI -> resolveGeminiGenerateContentEndpoint(profile.baseUrl, profile.modelName)
            else -> resolveChatCompletionsEndpoint(profile.baseUrl)
        }
    }

    internal fun buildAuthHeaders(providerKind: AgentProviderKind, apiKey: String): Map<String, String> {
        val trimmedKey = apiKey.trim()
        val headers = LinkedHashMap<String, String>()
        when (providerKind) {
            AgentProviderKind.ANTHROPIC -> {
                headers["anthropic-version"] = ANTHROPIC_API_VERSION
                if (trimmedKey.isNotEmpty()) {
                    headers["x-api-key"] = trimmedKey
                }
            }
            AgentProviderKind.GEMINI -> {
                if (trimmedKey.isNotEmpty()) {
                    headers["x-goog-api-key"] = trimmedKey
                }
            }
            else -> {
                if (trimmedKey.isNotEmpty()) {
                    headers["Authorization"] = "Bearer $trimmedKey"
                }
            }
        }
        return headers
    }

    internal fun buildChatPayload(
        profile: AgentModelProfile,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): JsonObject {
        return when (profile.providerKind) {
            AgentProviderKind.ANTHROPIC -> buildAnthropicChatPayload(profile, messages, tools)
            AgentProviderKind.GEMINI -> buildGeminiChatPayload(profile, messages, tools)
            else -> buildOpenAiChatPayload(profile, messages, tools)
        }
    }

    internal fun resolveOpenAiReasoningEffort(profile: AgentModelProfile): String = when (profile.thinkingEffort) {
        AgentThinkingEffort.LOW -> "low"
        AgentThinkingEffort.MEDIUM -> "medium"
        AgentThinkingEffort.HIGH -> "high"
        AgentThinkingEffort.MAX -> "high"
    }

    private fun buildOpenAiChatPayload(
        profile: AgentModelProfile,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): JsonObject = buildJsonObject {
        put("model", profile.modelName.trim())
        if (!profile.usesReasoningChatProtocol) put("temperature", profile.temperature.coerceIn(0.0, 2.0))
        if (profile.usesReasoningChatProtocol && profile.thinkingEnabled) {
            put("reasoning_effort", resolveOpenAiReasoningEffort(profile))
        }
        if (profile.maxTokens > 0) {
            val effectiveMaxTokens = if (profile.usesReasoningChatProtocol && profile.thinkingEnabled && profile.thinkingEffort == AgentThinkingEffort.MAX) {
                maxOf(profile.maxTokens, 16384)
            } else {
                profile.maxTokens
            }
            put(if (profile.usesReasoningChatProtocol) "max_completion_tokens" else "max_tokens", effectiveMaxTokens)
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
                        add(encodeOpenAiToolSpec(spec))
                    }
                }
            )
            put("tool_choice", "auto")
        }
    }

    private fun buildAnthropicChatPayload(
        profile: AgentModelProfile,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): JsonObject {
        val systemPrompt = messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .mapNotNull { it.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .joinToString("\n\n")

        val mergedMessages = mutableListOf<Pair<String, MutableList<JsonObject>>>()
        val nativeToolIds = mutableMapOf<String, String>()

        fun appendBlocks(targetRole: String, blocks: List<JsonObject>) {
            if (blocks.isEmpty()) return
            val last = mergedMessages.lastOrNull()
            if (last != null && last.first == targetRole) {
                last.second.addAll(blocks)
            } else {
                mergedMessages.add(targetRole to blocks.toMutableList())
            }
        }

        messages.forEach { msg ->
            when (msg.role.lowercase(Locale.ROOT)) {
                "system" -> Unit
                "tool" -> {
                    val toolUseId = msg.toolCallId?.trim().orEmpty().ifBlank { "tool_call_unknown" }
                    val block = buildJsonObject {
                        put("type", "tool_result")
                        put("tool_use_id", nativeToolIds[toolUseId] ?: toolUseId)
                        put("content", msg.content.orEmpty())
                    }
                    appendBlocks("user", listOf(block))
                }
                "assistant" -> {
                    msg.nativeReplay?.takeIf { it.provider == AgentProviderKind.ANTHROPIC }?.let { replay ->
                        val calls = replay.blocks.filter {
                            it["type"].asStringOrNull() == "tool_use" && !it["name"].asStringOrNull().isNullOrBlank()
                        }
                        msg.toolCalls.zip(calls).forEach { (call, native) ->
                            native["id"].asStringOrNull()?.let { nativeToolIds[call.id] = it }
                        }
                        appendBlocks("assistant", replay.blocks)
                        return@forEach
                    }
                    val blocks = mutableListOf<JsonObject>()
                    val text = msg.content.orEmpty()
                    if (text.isNotBlank()) {
                        blocks.add(
                            buildJsonObject {
                                put("type", "text")
                                put("text", text)
                            }
                        )
                    }
                    msg.toolCalls.forEach { call ->
                        blocks.add(
                            buildJsonObject {
                                put("type", "tool_use")
                                put("id", call.id.ifBlank { "toolu_unknown" })
                                put("name", call.name)
                                put("input", parseJsonObjectOrEmpty(call.argumentsJson))
                            }
                        )
                    }
                    appendBlocks("assistant", blocks)
                }
                else -> {
                    if (msg.content.isNullOrBlank()) return@forEach
                    val block = buildJsonObject {
                        put("type", "text")
                        put("text", msg.content.orEmpty())
                    }
                    appendBlocks("user", listOf(block))
                }
            }
        }

        val configuredMaxTokens = if (profile.maxTokens > 0) profile.maxTokens else DEFAULT_ANTHROPIC_MAX_TOKENS
        return buildJsonObject {
            put("model", profile.modelName.trim())
            if (profile.thinkingEnabled) {
                val budgetTokens = profile.thinkingEffort.budgetTokens
                put("max_tokens", maxOf(configuredMaxTokens, budgetTokens + 2048))
                put(
                    "thinking",
                    buildJsonObject {
                        put("type", "enabled")
                        put("budget_tokens", budgetTokens)
                    }
                )
            } else {
                put("max_tokens", configuredMaxTokens)
                put("temperature", profile.temperature.coerceIn(0.0, 1.0))
            }
            if (systemPrompt.isNotEmpty()) {
                put("system", systemPrompt)
            }
            put(
                "messages",
                buildJsonArray {
                    mergedMessages.forEach { (role, blocks) ->
                        add(
                            buildJsonObject {
                                put("role", role)
                                put(
                                    "content",
                                    buildJsonArray {
                                        blocks.forEach { add(it) }
                                    }
                                )
                            }
                        )
                    }
                }
            )
            if (tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        tools.forEach { spec ->
                            add(encodeAnthropicToolSpec(spec))
                        }
                    }
                )
            }
        }
    }

    private fun buildGeminiChatPayload(
        profile: AgentModelProfile,
        messages: List<AgentLlmMessage>,
        tools: List<AgentToolSpec>
    ): JsonObject {
        val systemPrompt = messages
            .filter { it.role.equals("system", ignoreCase = true) }
            .mapNotNull { it.content?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .joinToString("\n\n")

        val nativeCallIds = mutableMapOf<String, String>()
        val toolCallIdToName = HashMap<String, String>()
        val mergedContents = mutableListOf<Pair<String, MutableList<JsonObject>>>()

        fun appendParts(targetRole: String, parts: List<JsonObject>) {
            if (parts.isEmpty()) return
            val last = mergedContents.lastOrNull()
            if (last != null && last.first == targetRole) {
                last.second.addAll(parts)
            } else {
                mergedContents.add(targetRole to parts.toMutableList())
            }
        }

        messages.forEach { msg ->
            when (msg.role.lowercase(Locale.ROOT)) {
                "system" -> Unit
                "tool" -> {
                    val fnName = msg.name?.trim()?.takeIf { it.isNotEmpty() }
                        ?: msg.toolCallId?.trim()?.let { toolCallIdToName[it] }
                        ?: "tool_response"
                    val responseObj = parseToolResponseAsGeminiObject(msg.content.orEmpty())
                    val part = buildJsonObject {
                        put(
                            "functionResponse",
                            buildJsonObject {
                                nativeCallIds[msg.toolCallId]?.let { put("id", it) }
                                put("name", fnName)
                                put("response", responseObj)
                            }
                        )
                    }
                    appendParts("user", listOf(part))
                }
                "assistant" -> {
                    msg.nativeReplay?.takeIf { it.provider == AgentProviderKind.GEMINI }?.let { replay ->
                        val calls = replay.blocks.mapNotNull { it["functionCall"] as? JsonObject }
                        msg.toolCalls.zip(calls).forEach { (call, native) ->
                            toolCallIdToName[call.id] = call.name
                            native["id"].asStringOrNull()?.let { nativeCallIds[call.id] = it }
                        }
                        appendParts("model", replay.blocks)
                        return@forEach
                    }
                    val parts = mutableListOf<JsonObject>()
                    val text = msg.content.orEmpty()
                    if (text.isNotEmpty()) {
                        parts.add(
                            buildJsonObject {
                                put("text", text)
                            }
                        )
                    }
                    msg.toolCalls.forEach { call ->
                        if (call.id.isNotBlank() && call.name.isNotBlank()) {
                            toolCallIdToName[call.id] = call.name
                        }
                        parts.add(
                            buildJsonObject {
                                put(
                                    "functionCall",
                                    buildJsonObject {
                                        put("name", call.name)
                                        put("args", parseJsonObjectOrEmpty(call.argumentsJson))
                                    }
                                )
                            }
                        )
                    }
                    if (parts.isEmpty()) {
                        parts.add(
                            buildJsonObject {
                                put("text", "")
                            }
                        )
                    }
                    appendParts("model", parts)
                }
                else -> {
                    val part = buildJsonObject {
                        put("text", msg.content.orEmpty())
                    }
                    appendParts("user", listOf(part))
                }
            }
        }

        return buildJsonObject {
            if (systemPrompt.isNotEmpty()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put(
                            "parts",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("text", systemPrompt)
                                    }
                                )
                            }
                        )
                    }
                )
            }
            put(
                "contents",
                buildJsonArray {
                    mergedContents.forEach { (role, parts) ->
                        add(
                            buildJsonObject {
                                put("role", role)
                                put(
                                    "parts",
                                    buildJsonArray {
                                        parts.forEach { add(it) }
                                    }
                                )
                            }
                        )
                    }
                }
            )
            if (tools.isNotEmpty()) {
                put(
                    "tools",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put(
                                    "functionDeclarations",
                                    buildJsonArray {
                                        tools.forEach { spec ->
                                            add(encodeGeminiFunctionDeclaration(spec))
                                        }
                                    }
                                )
                            }
                        )
                    }
                )
            }
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", profile.temperature.coerceIn(0.0, 2.0))
                    if (profile.thinkingEnabled) {
                        put("maxOutputTokens", maxOf(profile.maxTokens, profile.thinkingEffort.budgetTokens + 2048))
                    } else if (profile.maxTokens > 0) {
                        put("maxOutputTokens", profile.maxTokens)
                    }
                    if (profile.thinkingEnabled) {
                        put(
                            "thinkingConfig",
                            buildJsonObject {
                                put("includeThoughts", true)
                                put("thinkingBudget", profile.thinkingEffort.budgetTokens)
                            }
                        )
                    }
                }
            )
        }
    }

    private fun buildVisionPayload(
        profile: AgentModelProfile,
        promptText: String,
        remoteImageUrl: String?,
        encodedLocalImage: EncodedVisionImage?
    ): JsonObject {
        val visionMaxTokens = min(profile.maxTokens.coerceAtLeast(512), 2048)
        return when (profile.providerKind) {
            AgentProviderKind.ANTHROPIC -> buildJsonObject {
                put("model", profile.modelName.trim())
                put("temperature", 0.1)
                put("max_tokens", visionMaxTokens)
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
                                        if (encodedLocalImage != null) {
                                            add(
                                                buildJsonObject {
                                                    put("type", "image")
                                                    put(
                                                        "source",
                                                        buildJsonObject {
                                                            put("type", "base64")
                                                            put("media_type", encodedLocalImage.mimeType)
                                                            put("data", encodedLocalImage.base64Data)
                                                        }
                                                    )
                                                }
                                            )
                                        } else if (!remoteImageUrl.isNullOrBlank()) {
                                            add(
                                                buildJsonObject {
                                                    put("type", "image")
                                                    put(
                                                        "source",
                                                        buildJsonObject {
                                                            put("type", "url")
                                                            put("url", remoteImageUrl)
                                                        }
                                                    )
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                )
            }
            AgentProviderKind.GEMINI -> buildJsonObject {
                put(
                    "contents",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("role", "user")
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(
                                            buildJsonObject {
                                                put("text", promptText)
                                            }
                                        )
                                        if (encodedLocalImage != null) {
                                            add(
                                                buildJsonObject {
                                                    put(
                                                        "inlineData",
                                                        buildJsonObject {
                                                            put("mimeType", encodedLocalImage.mimeType)
                                                            put("data", encodedLocalImage.base64Data)
                                                        }
                                                    )
                                                }
                                            )
                                        }
                                    }
                                )
                            }
                        )
                    }
                )
                put(
                    "generationConfig",
                    buildJsonObject {
                        put("temperature", 0.1)
                        put("maxOutputTokens", visionMaxTokens)
                    }
                )
            }
            else -> {
                val imageUrlForPayload = encodedLocalImage?.toDataUrl() ?: remoteImageUrl.orEmpty()
                buildJsonObject {
                    put("model", profile.modelName.trim())
                    if (!profile.usesReasoningChatProtocol) put("temperature", 0.1)
                    put(if (profile.usesReasoningChatProtocol) "max_completion_tokens" else "max_tokens", visionMaxTokens)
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
                                                            put("url", imageUrlForPayload)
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
            }
        }
    }

    private suspend fun executePostWithRetry(
        endpoint: String,
        headers: Map<String, String>,
        bodyJson: String,
        timeoutSec: Int
    ): String = withContext(Dispatchers.IO) {
        val effectiveTimeout = timeoutSec.coerceIn(15, 600).toLong()
        val client = if (submissionClient.readTimeoutMillis.toLong() == effectiveTimeout * 1000L) {
            submissionClient
        } else {
            submissionClient.newBuilder()
                .readTimeout(effectiveTimeout, TimeUnit.SECONDS)
                .writeTimeout(effectiveTimeout, TimeUnit.SECONDS)
                .callTimeout(effectiveTimeout + 30L, TimeUnit.SECONDS)
                .build()
        }

        val submission = currentCoroutineContext()[ModelSubmission]
        val credentials = SecretRedactor.credentials(headers)
        for (attempt in 0..maxRetries.coerceAtLeast(0)) {
            currentCoroutineContext().ensureActive()
            try {
                val requestBuilder = Request.Builder()
                    .url(endpoint)
                    .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")

                headers.forEach { (key, value) ->
                    requestBuilder.header(key, value)
                }

                val call = client.newCall(requestBuilder.build())
                submission?.begin(call.request())
                val response = call.awaitResponse { res ->
                    if (res.request.method != "POST") throw IOException("模型请求被重定向为非提交请求，已停止重试")
                    RawHttpResponse(res.code, res.isSuccessful, res.body?.string().orEmpty(), res.header("Retry-After"))
                }
                submission?.received(response.code)
                if (response.isSuccessful) {
                    return@withContext response.body
                }

                val isRetryable = response.code == 429 || response.code == 503
                val errorDetail = SecretRedactor.redactKnown(
                    extractApiErrorMessage(response.body).ifBlank { response.body }, *credentials
                ).take(300)

                if (!isRetryable) {
                    throw NonRetryableHttpException(
                        statusCode = response.code,
                        message = "LLM 请求失败 (HTTP ${response.code}): $errorDetail"
                    )
                }

                if (attempt < maxRetries) {
                    submission?.prepareRetry()
                    val retryAfterSec = response.retryAfterHeader?.trim()?.toLongOrNull()
                    val delayMs = computeBackoffDelayMs(attempt, retryAfterSec)
                    delay(delayMs)
                } else {
                    throw IOException("LLM 请求失败 (HTTP ${response.code}): $errorDetail")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (nonRetryable: NonRetryableHttpException) {
                throw nonRetryable
            } catch (_: IllegalArgumentException) {
                throw IllegalArgumentException("LLM 接口地址或鉴权头格式无效")
            } catch (ioe: IOException) {
                throw AgentTransportExhaustedException(SecretRedactor.redactKnown(ioe.message.orEmpty(), *credentials))
            }
        }
        throw AgentTransportExhaustedException("LLM 请求重试次数已用尽")
    }

    // Gemini fileData requires a provider file URI. Fetch HTTP images separately without model headers.
    private suspend fun downloadVisionImage(url: String): EncodedVisionImage {
        val request = Request.Builder().url(url).get().build()
        return httpClient.newCall(request).awaitResponse { response ->
            val body = response.body ?: throw IOException("图片为空")
            if (!response.isSuccessful || body.contentLength() > VISION_RAW_FALLBACK_MAX_BYTES) {
                throw IOException("图片下载失败或过大")
            }
            val source = body.source()
            if (source.request(VISION_RAW_FALLBACK_MAX_BYTES + 1)) throw IOException("图片超过 4MB")
            val bytes = source.readByteArray()
            val mime = when {
                bytes.size >= 8 && bytes.copyOfRange(0, 8).contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> "image/png"
                bytes.size >= 3 && bytes[0] == (-1).toByte() && bytes[1] == (-40).toByte() && bytes[2] == (-1).toByte() -> "image/jpeg"
                bytes.size >= 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
                else -> throw IOException("不支持的图片格式")
            }
            EncodedVisionImage(mime, Base64.getEncoder().encodeToString(bytes))
        }
    }

    private suspend fun <T> Call.awaitResponse(read: (Response) -> T): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            try {
                cancel()
            } catch (_: Throwable) {
                // ignore cancellation close error
            }
        }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    cont.resumeWithException(e)
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { res ->
                        val rawResponse = read(res)
                        if (cont.isActive) {
                            cont.resume(rawResponse)
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ioe: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(ioe)
                    }
                } catch (err: Throwable) {
                    if (cont.isActive) {
                        cont.resumeWithException(err)
                    }
                }
            }
        })
    }

    private fun computeBackoffDelayMs(attempt: Int, retryAfterSeconds: Long?): Long {
        if (retryAfterSeconds != null && retryAfterSeconds > 0L) {
            return retryAfterSeconds.coerceAtMost(30L) * 1000L
        }
        val exp = baseRetryDelayMs * 2.0.pow(attempt.toDouble()).toLong()
        val jitter = Random.nextLong(100L, 450L)
        return (exp + jitter).coerceAtMost(20_000L)
    }

    internal fun encodeMessage(msg: AgentLlmMessage): JsonObject = buildJsonObject {
        put("role", msg.role)
        if (msg.content != null) {
            put("content", msg.content)
        } else if (msg.toolCalls.isNotEmpty()) {
            put("content", JsonNull)
        } else {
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

    private fun encodeOpenAiToolSpec(spec: AgentToolSpec): JsonObject {
        val parametersElement = parseSchemaObjectOrDefault(spec.parametersSchemaJson)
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

    private fun encodeAnthropicToolSpec(spec: AgentToolSpec): JsonObject {
        val schemaElement = parseSchemaObjectOrDefault(spec.parametersSchemaJson)
        return buildJsonObject {
            put("name", spec.name)
            put("description", spec.description)
            put("input_schema", schemaElement)
        }
    }

    private fun encodeGeminiFunctionDeclaration(spec: AgentToolSpec): JsonObject {
        val sanitizedSchema = sanitizeSchemaForGemini(parseSchemaObjectOrDefault(spec.parametersSchemaJson))
        return buildJsonObject {
            put("name", spec.name)
            put("description", spec.description)
            put("parameters", sanitizedSchema)
        }
    }

    internal fun parseTurnResult(rawResponse: String): AgentLlmTurnResult =
        parseOpenAiTurnResult(rawResponse)

    internal fun parseTurnResult(providerKind: AgentProviderKind, rawResponse: String): AgentLlmTurnResult {
        return when (providerKind) {
            AgentProviderKind.ANTHROPIC -> parseAnthropicTurnResult(rawResponse)
            AgentProviderKind.GEMINI -> parseGeminiTurnResult(rawResponse)
            else -> parseOpenAiTurnResult(rawResponse)
        }
    }

    private fun parseOpenAiTurnResult(rawResponse: String): AgentLlmTurnResult {
        return try {
            val root = json.parseToJsonElement(rawResponse).asJsonObjectOrNull()
                ?: throw IOException("LLM 响应根节点不是 JSON 对象")
            val choices = root["choices"].asJsonArrayOrNull()
                ?: throw IOException("LLM 响应缺少 choices 字段")
            if (choices.isEmpty()) {
                throw IOException("LLM 响应 choices 为空")
            }
            val firstChoice = choices[0].asJsonObjectOrNull()
                ?: throw IOException("LLM 响应 choices[0] 不是对象")
            val finishReason = firstChoice["finish_reason"].asStringOrNull().orEmpty()
            val messageObj = firstChoice["message"].asJsonObjectOrNull()
                ?: throw IOException("LLM 响应缺少 message 对象")

            val content = extractContentText(messageObj["content"])
            val reasoningContent = messageObj["reasoning_content"].asStringOrNull()
                ?: messageObj["reasoning"].asStringOrNull()
                ?: ""

            val toolCalls = parseOpenAiToolCalls(messageObj["tool_calls"])
            AgentLlmTurnResult(
                content = content,
                reasoningContent = reasoningContent,
                toolCalls = toolCalls,
                finishReason = finishReason
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            throw ioe
        } catch (err: Exception) {
            throw IOException("LLM 响应 JSON 解析失败")
        }
    }

    private fun parseAnthropicTurnResult(rawResponse: String): AgentLlmTurnResult {
        return try {
            val root = json.parseToJsonElement(rawResponse).asJsonObjectOrNull()
                ?: throw IOException("Anthropic 响应根节点不是 JSON 对象")
            val contentBlocks = root["content"].asJsonArrayOrNull()
                ?: throw IOException("Anthropic 响应缺少 content 数组")
            val finishReason = root["stop_reason"].asStringOrNull().orEmpty()

            val textParts = mutableListOf<String>()
            val thinkingParts = mutableListOf<String>()
            val toolCalls = mutableListOf<AgentLlmToolCall>()

            contentBlocks.forEachIndexed { idx, element ->
                val block = element.asJsonObjectOrNull() ?: return@forEachIndexed
                when (block["type"].asStringOrNull()?.lowercase(Locale.ROOT)) {
                    "text" -> {
                        block["text"].asStringOrNull()?.let { textParts.add(it) }
                    }
                    "thinking" -> {
                        val thinkingText = block["thinking"].asStringOrNull()
                            ?: block["text"].asStringOrNull()
                        if (!thinkingText.isNullOrEmpty()) {
                            thinkingParts.add(thinkingText)
                        }
                    }
                    "tool_use" -> {
                        val name = block["name"].asStringOrNull()?.trim().orEmpty()
                        if (name.isEmpty()) return@forEachIndexed
                        val id = block["id"].asStringOrNull()?.trim().orEmpty()
                            .ifBlank { "toolu_${System.currentTimeMillis()}_$idx" }
                        val argsJson = encodeToolArgumentsElement(block["input"])
                        toolCalls.add(
                            AgentLlmToolCall(
                                id = id,
                                name = name,
                                argumentsJson = argsJson
                            )
                        )
                    }
                }
            }

            AgentLlmTurnResult(
                content = textParts.joinToString("\n"),
                reasoningContent = thinkingParts.joinToString("\n"),
                toolCalls = toolCalls,
                nativeReplay = AgentNativeReplay(AgentProviderKind.ANTHROPIC, contentBlocks.filterIsInstance<JsonObject>()),
                finishReason = finishReason
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            throw ioe
        } catch (err: Exception) {
            throw IOException("Anthropic 响应 JSON 解析失败")
        }
    }

    private fun parseGeminiTurnResult(rawResponse: String): AgentLlmTurnResult {
        return try {
            val root = json.parseToJsonElement(rawResponse).asJsonObjectOrNull()
                ?: throw IOException("Gemini 响应根节点不是 JSON 对象")
            val candidates = root["candidates"].asJsonArrayOrNull()
                ?: throw IOException("Gemini 响应缺少 candidates 字段")
            if (candidates.isEmpty()) {
                throw IOException("Gemini 响应 candidates 为空")
            }
            val firstCandidate = candidates[0].asJsonObjectOrNull()
                ?: throw IOException("Gemini 响应 candidates[0] 不是对象")
            val finishReason = firstCandidate["finishReason"].asStringOrNull().orEmpty()
            val contentObj = firstCandidate["content"].asJsonObjectOrNull()
            val parts = contentObj?.get("parts").asJsonArrayOrNull().orEmpty()

            val textParts = mutableListOf<String>()
            val thoughtParts = mutableListOf<String>()
            val toolCalls = mutableListOf<AgentLlmToolCall>()

            parts.forEachIndexed { idx, element ->
                val part = element.asJsonObjectOrNull() ?: return@forEachIndexed
                val thoughtFlag = part["thought"].asBooleanOrNull() == true
                val thoughtTextField = if (part["thought"] is JsonPrimitive && part["thought"].asBooleanOrNull() == null) {
                    part["thought"].asStringOrNull()
                } else {
                    null
                }
                if (!thoughtTextField.isNullOrEmpty()) {
                    thoughtParts.add(thoughtTextField)
                }

                val text = part["text"].asStringOrNull()
                if (!text.isNullOrEmpty()) {
                    if (thoughtFlag) {
                        thoughtParts.add(text)
                    } else {
                        textParts.add(text)
                    }
                }

                val fnCall = part["functionCall"].asJsonObjectOrNull()
                if (fnCall != null) {
                    val name = fnCall["name"].asStringOrNull()?.trim().orEmpty()
                    if (name.isNotEmpty()) {
                        val id = fnCall["id"].asStringOrNull()?.trim().orEmpty()
                            .ifBlank { "gemini_call_${System.currentTimeMillis()}_$idx" }
                        val argsJson = encodeToolArgumentsElement(fnCall["args"])
                        toolCalls.add(
                            AgentLlmToolCall(
                                id = id,
                                name = name,
                                argumentsJson = argsJson
                            )
                        )
                    }
                }
            }

            AgentLlmTurnResult(
                content = textParts.joinToString("\n"),
                reasoningContent = thoughtParts.joinToString("\n"),
                toolCalls = toolCalls,
                nativeReplay = AgentNativeReplay(AgentProviderKind.GEMINI, parts.filterIsInstance<JsonObject>()),
                finishReason = finishReason
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ioe: IOException) {
            throw ioe
        } catch (err: Exception) {
            throw IOException("Gemini 响应 JSON 解析失败")
        }
    }

    private fun extractContentText(element: JsonElement?): String {
        if (element == null) return ""
        return when (element) {
            is JsonPrimitive -> element.contentOrNull.orEmpty()
            is JsonArray -> element.mapNotNull { item ->
                val obj = item.asJsonObjectOrNull() ?: return@mapNotNull null
                obj["text"].asStringOrNull()
            }.joinToString("\n")
            else -> ""
        }
    }

    private fun parseOpenAiToolCalls(element: JsonElement?): List<AgentLlmToolCall> {
        val array = element.asJsonArrayOrNull() ?: return emptyList()
        return array.mapIndexedNotNull { idx, item ->
            val obj = item.asJsonObjectOrNull() ?: return@mapIndexedNotNull null
            val fn = obj["function"].asJsonObjectOrNull() ?: return@mapIndexedNotNull null
            val name = fn["name"].asStringOrNull()?.trim().orEmpty()
            if (name.isEmpty()) return@mapIndexedNotNull null
            val id = obj["id"].asStringOrNull()?.trim()
                .orEmpty()
                .ifBlank { "call_${System.currentTimeMillis()}_$idx" }
            val argsJson = encodeToolArgumentsElement(fn["arguments"])
            AgentLlmToolCall(id = id, name = name, argumentsJson = argsJson)
        }
    }

    private fun encodeToolArgumentsElement(argsElement: JsonElement?): String {
        return when (argsElement) {
            is JsonPrimitive -> argsElement.contentOrNull.orEmpty().ifBlank { "{}" }
            is JsonObject -> argsElement.toString()
            else -> "{}"
        }
    }

    internal fun parseVisionInspectionResult(rawContent: String): VisionInspectionResult {
        val cleaned = stripMarkdownCodeFences(rawContent).trim()
        val jsonBlock = extractFirstJsonObject(cleaned)
        if (jsonBlock != null) {
            val parsed = try {
                json.parseToJsonElement(jsonBlock).asJsonObjectOrNull()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if (parsed != null) {
                val score = (parsed["score"].asIntOrNull() ?: 80).coerceIn(0, 100)
                val passed = parsed["passed"].asBooleanOrNull() ?: (score >= 70)
                val summary = parsed["summary"].asStringOrNull().orEmpty()
                    .ifBlank { if (passed) "视觉质检通过" else "视觉质检发现一致性问题" }
                val issues = parsed["issues"].asJsonArrayOrNull()?.mapNotNull { item ->
                    extractIssueString(item)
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

    private fun extractIssueString(item: JsonElement): String? {
        return when (item) {
            is JsonPrimitive -> item.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            is JsonObject -> {
                item["message"].asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: item["description"].asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: item["text"].asStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: item.toString().take(160)
            }
            else -> null
        }
    }

    internal fun encodeLocalImageSafely(imageFile: File): EncodedVisionImage {
        val fileLength = imageFile.length()
        if (!imageFile.exists() || !imageFile.isFile || fileLength <= 0L) {
            throw IOException("待检图片不存在或为空: ${imageFile.absolutePath}")
        }

        val forceCompress = fileLength > VISION_COMPRESS_THRESHOLD_BYTES
        val compressedJpeg = downsampleAndCompressToJpeg(imageFile, fileLength, forceCompress)
        if (compressedJpeg != null) {
            if (compressedJpeg.size.toLong() > VISION_RAW_FALLBACK_MAX_BYTES) {
                throw IOException("图片压缩后仍超过安全体积上限 (4MB)")
            }
            return EncodedVisionImage(
                mimeType = "image/jpeg",
                base64Data = Base64.getEncoder().encodeToString(compressedJpeg)
            )
        }

        if (fileLength > VISION_RAW_FALLBACK_MAX_BYTES) {
            val sizeMb = String.format(Locale.US, "%.2f", fileLength.toDouble() / (1024.0 * 1024.0))
            throw IOException("待检图片过大 (${sizeMb}MB)，超过安全上限 4MB 且当前环境无法降采样压缩")
        }

        val rawBytes = imageFile.readBytes()
        val mimeType = detectImageMimeType(imageFile)
        return EncodedVisionImage(
            mimeType = mimeType,
            base64Data = Base64.getEncoder().encodeToString(rawBytes)
        )
    }

    private fun downsampleAndCompressToJpeg(
        imageFile: File,
        fileLength: Long,
        forceCompress: Boolean
    ): ByteArray? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
            val srcW = bounds.outWidth
            val srcH = bounds.outHeight
            if (srcW <= 0 || srcH <= 0) return null
            if (!forceCompress && max(srcW, srcH) <= VISION_MAX_EDGE_PX && fileLength <= VISION_MAX_BYTES) {
                return null
            }

            var sampleSize = 1
            while (max(srcW / sampleSize, srcH / sampleSize) > VISION_MAX_EDGE_PX * 2) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeFile(imageFile.absolutePath, decodeOpts)
                ?: return null

            val longest = max(decoded.width, decoded.height)
            val workingBitmap: Bitmap = if (longest > VISION_MAX_EDGE_PX) {
                val scale = VISION_MAX_EDGE_PX.toFloat() / longest.toFloat()
                val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
                val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                if (scaled != decoded) {
                    decoded.recycle()
                }
                scaled
            } else {
                decoded
            }

            try {
                val baos = ByteArrayOutputStream()
                var quality = 85
                workingBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                while (baos.size() > VISION_MAX_BYTES && quality > 40) {
                    baos.reset()
                    quality -= 10
                    workingBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                }
                val bytes = baos.toByteArray()
                if (bytes.isEmpty()) null else bytes
            } finally {
                workingBitmap.recycle()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseSchemaObjectOrDefault(schemaJson: String): JsonObject {
        val parsed = try {
            json.parseToJsonElement(schemaJson).asJsonObjectOrNull()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        return parsed ?: buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {})
        }
    }

    private fun sanitizeSchemaForGemini(element: JsonElement): JsonElement {
        return when (element) {
            is JsonObject -> buildJsonObject {
                element.forEach { (key, value) ->
                    if (key != "additionalProperties" && key != "\$schema") {
                        put(key, sanitizeSchemaForGemini(value))
                    }
                }
            }
            is JsonArray -> buildJsonArray {
                element.forEach { item ->
                    add(sanitizeSchemaForGemini(item))
                }
            }
            else -> element
        }
    }

    private fun parseJsonObjectOrEmpty(rawJson: String): JsonObject {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return buildJsonObject {}
        val parsed = try {
            json.parseToJsonElement(trimmed).asJsonObjectOrNull()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        return parsed ?: buildJsonObject {}
    }

    private fun parseToolResponseAsGeminiObject(rawContent: String): JsonObject {
        val trimmed = rawContent.trim()
        if (trimmed.startsWith("{")) {
            val parsedObj = try {
                json.parseToJsonElement(trimmed).asJsonObjectOrNull()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if (parsedObj != null) {
                return parsedObj
            }
        }
        return buildJsonObject {
            put("result", rawContent)
        }
    }

    private fun isRemoteHttpUrl(path: String): Boolean =
        path.startsWith("http://", ignoreCase = true) || path.startsWith("https://", ignoreCase = true)

    private fun extractApiErrorMessage(rawBody: String): String {
        if (rawBody.isBlank()) return ""
        return try {
            val rootElement = json.parseToJsonElement(rawBody)
            val obj = rootElement.asJsonObjectOrNull()
                ?: rootElement.asJsonArrayOrNull()?.firstOrNull().asJsonObjectOrNull()
                ?: return ""
            val errObj = obj["error"].asJsonObjectOrNull()
            errObj?.get("message").asStringOrNull()
                ?: obj["message"].asStringOrNull()
                ?: ""
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            ""
        }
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

    internal fun resolveChatCompletionsEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/chat/completions", ignoreCase = true) -> trimmed
            else -> "$trimmed/chat/completions"
        }
    }

    internal fun resolveAnthropicMessagesEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when {
            trimmed.endsWith("/v1/messages", ignoreCase = true) -> trimmed
            trimmed.endsWith("/messages", ignoreCase = true) -> trimmed
            trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/messages"
            else -> "$trimmed/v1/messages"
        }
    }

    internal fun resolveGeminiGenerateContentEndpoint(baseUrl: String, modelName: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val cleanModel = modelName.trim().removePrefix("models/")
        return when {
            trimmed.contains(":generateContent", ignoreCase = true) -> trimmed
            trimmed.endsWith("/models", ignoreCase = true) -> "$trimmed/$cleanModel:generateContent"
            trimmed.contains("/models/", ignoreCase = true) -> "$trimmed:generateContent"
            trimmed.endsWith("/v1beta", ignoreCase = true) || trimmed.endsWith("/v1", ignoreCase = true) ->
                "$trimmed/models/$cleanModel:generateContent"
            else -> "$trimmed/v1beta/models/$cleanModel:generateContent"
        }
    }

    internal fun resolveModelsListEndpoint(providerKind: AgentProviderKind, baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return when (providerKind) {
            AgentProviderKind.GEMINI -> when {
                trimmed.endsWith("/models", ignoreCase = true) -> trimmed
                trimmed.endsWith("/v1beta", ignoreCase = true) || trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/models"
                else -> "$trimmed/v1beta/models"
            }
            AgentProviderKind.ANTHROPIC -> when {
                trimmed.endsWith("/v1/models", ignoreCase = true) -> trimmed
                trimmed.endsWith("/models", ignoreCase = true) -> trimmed
                trimmed.endsWith("/v1/messages", ignoreCase = true) -> trimmed.removeSuffix("/messages") + "/models"
                trimmed.endsWith("/v1", ignoreCase = true) -> "$trimmed/models"
                else -> "$trimmed/v1/models"
            }
            else -> when {
                trimmed.endsWith("/models", ignoreCase = true) -> trimmed
                trimmed.endsWith("/chat/completions", ignoreCase = true) -> trimmed.removeSuffix("/chat/completions") + "/models"
                else -> "$trimmed/models"
            }
        }
    }

    internal fun parseModelsListResponse(providerKind: AgentProviderKind, rawBody: String): List<String> {
        val root = runCatching { json.parseToJsonElement(rawBody).asJsonObjectOrNull() }.getOrNull() ?: return emptyList()
        if (root["error"] != null) return emptyList()
        val rawIds = when (providerKind) {
            AgentProviderKind.GEMINI -> root["models"]?.asJsonArrayOrNull().orEmpty().mapNotNull { item ->
                (item.asJsonObjectOrNull()?.get("name") as? JsonPrimitive)?.takeIf { it.isString }?.content?.removePrefix("models/")?.trim()
            }
            else -> root["data"]?.asJsonArrayOrNull().orEmpty().mapNotNull { item ->
                (item.asJsonObjectOrNull()?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            }
        }
        return rawIds
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()
            .take(120)
    }

    suspend fun probeProviderModels(
        providerKind: AgentProviderKind,
        baseUrl: String,
        apiKey: String
    ): AgentProviderProbeResult {
        if (providerKind == AgentProviderKind.LOCAL_BUILTIN) {
            return AgentProviderProbeResult(
                ok = true,
                latencyMs = 0L,
                models = listOf("local-demo-engine", "local-tts"),
                message = "本地免费演练引擎就绪（免 API Key）"
            )
        }
        if (providerKind !in setOf(AgentProviderKind.OPENAI_COMPATIBLE, AgentProviderKind.ANTHROPIC, AgentProviderKind.GEMINI)) {
            return AgentProviderProbeResult(false, message = "此供应商不支持模型列表探测，请手动填写模型 ID")
        }
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isBlank()) {
            return AgentProviderProbeResult(ok = false, message = "请先填写 Base URL")
        }
        val endpoint = resolveModelsListEndpoint(providerKind, cleanUrl)
        val headers = buildAuthHeaders(providerKind, apiKey)
        val credentials = SecretRedactor.credentials(headers)
        val startedAt = System.currentTimeMillis()
        return withContext(Dispatchers.IO) {
            try {
                val client = httpClient.newBuilder()
                    .followRedirects(false)
                    .callTimeout(20L, TimeUnit.SECONDS)
                    .readTimeout(20L, TimeUnit.SECONDS)
                    .build()
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .get()
                    .header("Accept", "application/json")
                headers.forEach { (k, v) -> reqBuilder.header(k, v) }
                val response = client.newCall(reqBuilder.build()).awaitResponse { res ->
                    RawHttpResponse(
                        code = res.code,
                        isSuccessful = res.isSuccessful,
                        body = res.body?.source()?.let { source ->
                            if (source.request(2L * 1024 * 1024 + 1)) throw IOException("模型列表响应超过 2 MiB")
                            source.readUtf8()
                        }.orEmpty(),
                        retryAfterHeader = res.header("Retry-After")
                    )
                }
                val latency = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                if (response.isSuccessful) {
                    val models = parseModelsListResponse(providerKind, response.body)
                    AgentProviderProbeResult(
                        ok = models.isNotEmpty(),
                        latencyMs = latency,
                        models = models,
                        message = if (models.isNotEmpty()) {
                            "连接成功（${latency}ms），拉取到 ${models.size} 个可用模型"
                        } else {
                            "已连接，但响应中没有有效模型列表，请检查协议及接口地址"
                        }
                    )
                } else {
                    val detail = SecretRedactor.redactKnown(
                        extractApiErrorMessage(response.body).ifBlank { response.body },
                        *credentials
                    ).take(240)
                    AgentProviderProbeResult(
                        ok = false,
                        latencyMs = latency,
                        message = "HTTP ${response.code}${if (detail.isNotBlank()) "：$detail" else ""}"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                val latency = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                AgentProviderProbeResult(
                    ok = false,
                    latencyMs = latency,
                    message = "接口地址或密钥格式无效，请检查 Base URL 与 API Key"
                )
            } catch (e: Exception) {
                val latency = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                val safeMsg = SecretRedactor.redactKnown(e.message ?: e::class.java.simpleName, *credentials).take(240)
                AgentProviderProbeResult(
                    ok = false,
                    latencyMs = latency,
                    message = "连接失败：$safeMsg"
                )
            }
        }
    }

    private fun detectImageMimeType(file: File): String = detectImageMimeTypeFromPath(file.name)

    private fun detectImageMimeTypeFromPath(path: String): String {
        val clean = path.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }
    }

    private fun JsonElement?.asJsonObjectOrNull(): JsonObject? = this as? JsonObject

    private fun JsonElement?.asJsonArrayOrNull(): JsonArray? = this as? JsonArray

    private fun JsonElement?.asStringOrNull(): String? = (this as? JsonPrimitive)?.contentOrNull

    private fun JsonElement?.asIntOrNull(): Int? {
        val primitive = this as? JsonPrimitive ?: return null
        return primitive.intOrNull ?: primitive.doubleOrNull?.roundToInt()
    }

    private fun JsonElement?.asBooleanOrNull(): Boolean? = (this as? JsonPrimitive)?.booleanOrNull

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val ANTHROPIC_API_VERSION = "2023-06-01"
        private const val DEFAULT_ANTHROPIC_MAX_TOKENS = 4096
        private const val VISION_MAX_EDGE_PX = 1536
        private const val VISION_MAX_BYTES = 1_500_000
        internal const val VISION_COMPRESS_THRESHOLD_BYTES = 2L * 1024L * 1024L
        internal const val VISION_RAW_FALLBACK_MAX_BYTES = 4L * 1024L * 1024L

        fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .lanOnlyCleartext()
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
