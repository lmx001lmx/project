package com.huangguo.drama.data.remote

import com.huangguo.drama.agent.ScriptChatProtocol
import com.huangguo.drama.domain.model.ModelTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

const val DEFAULT_OKHTTP_MAX_REQUESTS: Int = 128
const val DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST: Int = 64

fun createHighConcurrencyOkHttpDispatcher(
    maxRequests: Int = DEFAULT_OKHTTP_MAX_REQUESTS,
    maxRequestsPerHost: Int = DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST
): Dispatcher = Dispatcher().apply {
    this.maxRequests = maxRequests.coerceAtLeast(1)
    this.maxRequestsPerHost = maxRequestsPerHost.coerceIn(1, this.maxRequests)
}

fun createHighConcurrencyConnectionPool(
    maxIdleConnections: Int = DEFAULT_OKHTTP_MAX_REQUESTS_PER_HOST,
    keepAliveMinutes: Long = 5L
): ConnectionPool = ConnectionPool(
    maxIdleConnections.coerceAtLeast(5),
    keepAliveMinutes.coerceAtLeast(1L),
    TimeUnit.MINUTES
)

/**
 * Coroutine-friendly sliding-window RPM limiter per model profile / endpoint bucket.
 */
class ProviderRpmLimiter(
    private val nowProvider: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val windowMs: Long = 60_000L
) {
    private class Bucket {
        val mutex = Mutex()
        val timestamps = ArrayDeque<Long>()
    }

    private val buckets = ConcurrentHashMap<String, Bucket>()

    suspend fun acquire(bucketKey: String, rpmLimit: Int) = waitForCapacity(bucketKey, rpmLimit, consume = true)

    // Vision can wait without retaining a large encoded request. The actual POST still needs a permit.
    suspend fun awaitCapacity(bucketKey: String, rpmLimit: Int) = waitForCapacity(bucketKey, rpmLimit, consume = false)

    private suspend fun waitForCapacity(bucketKey: String, rpmLimit: Int, consume: Boolean) {
        val limit = rpmLimit.coerceIn(0, 600)
        if (limit <= 0 || bucketKey.isBlank()) return
        val bucket = buckets.computeIfAbsent(bucketKey) { Bucket() }
        while (true) {
            coroutineContext.ensureActive()
            val waitMs = bucket.mutex.withLock {
                val now = nowProvider()
                val cutoff = now - windowMs
                while (bucket.timestamps.isNotEmpty() && bucket.timestamps.first() <= cutoff) {
                    bucket.timestamps.removeFirst()
                }
                if (bucket.timestamps.size < limit) {
                    if (consume) bucket.timestamps.addLast(now)
                    0L
                } else {
                    (bucket.timestamps.first() + windowMs - now).coerceAtLeast(10L)
                }
            }
            if (waitMs <= 0L) return
            delay(waitMs)
        }
    }

    companion object {
        val shared = ProviderRpmLimiter()
    }
}

object SecretRedactor {
    private const val REDACTED = "[REDACTED]"
    fun redact(raw: String): String = com.huangguo.drama.security.SecretRedactor.redact(raw)
    // A provider may echo a bare credential with no recognizable prefix or field name.
    // Replace it before truncation or pattern matching can leave fragments behind.
    fun redactKnown(raw: String, vararg credentials: String): String {
        var result = raw
        for (credential in credentials) {
            val key = credential.trim()
            if (key.isEmpty()) continue
            result = result.replace(key, REDACTED)
            if (key.any { it < ' ' || it == '"' || it == '\\' }) {
                result = result.replace(JsonPathExtractor.escapeJsonStringContent(key), REDACTED)
            }
        }
        return redactSensitiveText(result)
    }

    fun credentials(headers: Map<String, String>): Array<String> = headers.mapNotNull { (name, value) ->
        when {
            name.equals("Authorization", true) -> value.trim().substringAfter(' ')
            name.contains("key", true) || name.contains("token", true) || name.contains("auth", true) -> value
            else -> null
        }
    }.toTypedArray()
}

internal inline fun <T> withRedactedErrors(vararg credentials: String, block: () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    val message = SecretRedactor.redactKnown(e.message ?: e.javaClass.simpleName, *credentials)
    // Do not attach the original exception. Its cause, suppressed exceptions or body can contain the key.
    throw when (e) {
        is StreamSizeLimitException -> StreamSizeLimitException(message)
        is BudgetExceededException -> BudgetExceededException(message)
        is AdapterException -> AdapterException(e.httpCode, message, SecretRedactor.redactKnown(e.rawBody, *credentials), e.retryAfterMs, e.resultFileLookup)
        is IllegalArgumentException -> IllegalArgumentException(message)
        is IOException -> if (message == e.message && e.cause == null && e.suppressed.isEmpty()) e else IOException(message)
        else -> IllegalStateException(message)
    }
}

data class HttpCallResult(
    val code: Int,
    val isSuccessful: Boolean,
    val body: String,
    val parsedJson: JsonElement?,
    val retryAfterMs: Long? = null
)

data class ConnectionTestResult(
    val success: Boolean,
    val httpCode: Int,
    val message: String,
    val latencyMs: Long
)


internal fun requireSameHostUrl(
    candidate: String,
    trustedBaseUrl: String,
    fieldLabel: String
): String {
    val trimmed = candidate.trim()
    val parsed = trimmed.toHttpUrlOrNull()
        ?: throw AdapterException(0, "$fieldLabel 不是合法的 http(s):// 地址")
    val trusted = trustedBaseUrl.trim().toHttpUrlOrNull()
        ?: throw AdapterException(0, "配置的 baseUrl 无效，无法校验 $fieldLabel 的主机边界")
    if (!hasSameOrigin(parsed, trusted)) {
        throw AdapterException(
            0,
            "$fieldLabel 指向其他主机（${parsed.host}:${parsed.port}），与已配置的 ${trusted.host}:${trusted.port} 不一致，已拒绝携带认证头访问"
        )
    }
    return trimmed
}

internal fun hasSameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
    first.scheme == second.scheme && first.host == second.host && first.port == second.port


internal suspend fun <T> Call.readCancellable(read: (Response) -> T): T {
    // The caller's completion handler runs too late to interrupt a blocking read. A child
    // with no work of its own completes immediately when the parent starts cancelling.
    val signal = Job(coroutineContext[Job])
    signal.invokeOnCompletion { cause -> if (cause != null) cancel() }
    try {
        coroutineContext.ensureActive()
        return execute().use(read)
    } catch (e: IOException) {
        coroutineContext.ensureActive()
        throw e
    } finally {
        signal.complete()
    }
}

/** Derive from the guarded client so redirects, the connection pool and POST replay policy survive. */
fun OkHttpClient.withModelTimeouts(timeoutSec: Int, streaming: Boolean): OkHttpClient {
    val idle = timeoutSec.coerceIn(ModelTimeout.IDLE_SECONDS).toLong()
    val total = if (streaming) ModelTimeout.STREAM_SECONDS.toLong()
        else maxOf(ModelTimeout.REQUEST_SECONDS.toLong(), idle + 30)
    return newBuilder()
        .readTimeout(idle, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .callTimeout(total, TimeUnit.SECONDS)
        .build()
}

fun IOException.modelFailure(): IOException = when {
    this is java.net.SocketTimeoutException -> java.net.SocketTimeoutException("模型连接或读写超时 (timeout)，请检查网络和模型的读取超时设置")
    this is java.io.InterruptedIOException && message == "timeout" ->
        java.io.InterruptedIOException("模型请求总时长超限 (timeout)，请缩短单次生成内容")
    this is java.io.EOFException || message?.contains("unexpected end of stream", ignoreCase = true) == true ->
        IOException("模型响应中途断开 (unexpected end of stream)，请检查网络或中转服务")
    else -> this
}

fun OkHttpClient.forModelSubmissions(): OkHttpClient = newBuilder()
    .sameOriginRedirects()
    .retryOnConnectionFailure(false)
    .addNetworkInterceptor { chain ->
        val response = chain.proceed(chain.request())
        // OkHttp 4 also replays 503 + Retry-After: 0 independently of retryOnConnectionFailure.
        // Leave the response visible to our bounded retry loop, including its input checks.
        if (response.request.method == "POST" && response.code == 503 &&
            response.header("Retry-After")?.toLongOrNull() == 0L) {
            response.newBuilder().header("Retry-After", "1").build()
        } else response
    }
    .build()

/** Track the model POST separately from any later status or media GETs. */
class ModelSubmission(
    private val beforeBackoff: suspend () -> Unit = {},
    private val beforePost: suspend (retry: Boolean) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelSubmission>

    private var started = false
    private var responseCode: Int? = null
    private val rejected: Boolean get() = responseCode?.let { (it in 400..499 && it != 408) || it == 503 } == true
    val unresolved: Boolean get() = started && !rejected

    var imageRequest: com.huangguo.drama.domain.model.ImageRequestInfo? = null
    var requestFingerprint: String = ""
        private set
    var attemptFingerprint: String = ""
        private set

    suspend fun begin(request: Request) {
        check(!unresolved) { "上次模型提交结果待核实，已阻止重复请求" }
        // Model POSTs use repeatable JSON bodies. Do not retain credentials, URLs or prompt text.
        // Keep both the original request and its compatibility fallback (e.g. without emotion).
        val body = checkNotNull(request.body)
        check(!body.isOneShot() && !body.isDuplex()) { "无法核实模型请求身份" }
        val digest = HashingSink.sha256(blackholeSink())
        val url = request.url
        val endpoint = "${url.scheme}://${url.host}:${url.port}${url.encodedPath}"
        digest.buffer().use { sink ->
            sink.writeUtf8("$endpoint\n")
            body.writeTo(sink)
        }
        attemptFingerprint = digest.hash.hex()
        if (!started) {
            requestFingerprint = attemptFingerprint
        }
        beforePost(started)
        coroutineContext.ensureActive()
        started = true
        responseCode = null
    }

    fun received(code: Int) { responseCode = code }

    fun connectionFailedBeforeSend() { responseCode = 503 }

    suspend fun prepareRetry() {
        check(rejected) { "模型请求尚未明确拒绝" }
        beforeBackoff()
    }
}

class HttpAdapterSupport(
    httpClient: OkHttpClient,
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    private data class TrustedOrigin(val url: HttpUrl)

    val httpClient = httpClient.newBuilder()
        .sameOriginRedirects { chain -> chain.request().tag(TrustedOrigin::class.java)?.url }
        .build()
    // A POST may already be billable when the connection fails or the server returns 408.
    private val submissionClient = this.httpClient.forModelSubmissions()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun postJson(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap(),
        sameOriginOnly: Boolean = true,
        timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS
    ): HttpCallResult = executeCall(url, headers, bodyJson, sameOriginOnly, timeoutSec)

    suspend fun postJsonSseAssembled(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap(),
        protocol: ScriptChatProtocol,
        timeoutSec: Int,
        sameOriginOnly: Boolean = true
    ): HttpCallResult = withContext(Dispatchers.IO) {
        val parsedBody = JsonPathExtractor.parseOrNull(bodyJson) as? JsonObject
            ?: return@withContext postJson(url, bodyJson, headers, sameOriginOnly, timeoutSec)
        val streamBody = if (protocol == ScriptChatProtocol.GEMINI) {
            bodyJson
        } else {
            JsonObject(parsedBody + ("stream" to JsonPrimitive(true))).toString()
        }
        val credentials = SecretRedactor.credentials(headers)
        val job = coroutineContext[Job]
        withRedactedErrors(*credentials) {
            val builder = requestBuilder(url, sameOriginOnly)
                .post(streamBody.toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream, application/json")
            headers.forEach { (key, value) ->
                if (key.isNotBlank()) builder.header(key.trim(), value.trim())
            }
            executeCancellable(builder.build(), timeoutSec = timeoutSec, streaming = true) { resp ->
                if (!resp.isSuccessful) {
                    val raw = resp.body?.boundedText().orEmpty()
                    val body = SecretRedactor.redactKnown(raw, *credentials)
                    return@executeCancellable HttpCallResult(
                        code = resp.code,
                        isSuccessful = false,
                        body = body,
                        parsedJson = JsonPathExtractor.parseOrNull(body),
                        retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
                    )
                }
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!contentType.contains("text/event-stream")) {
                    val raw = resp.body?.boundedText().orEmpty()
                    return@executeCancellable HttpCallResult(
                        code = resp.code,
                        isSuccessful = true,
                        body = raw,
                        parsedJson = JsonPathExtractor.parseOrNull(raw),
                        retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
                    )
                }
                val stream = resp.body?.byteStream() ?: throw IOException("SSE 响应体为空")
                val assembled = StringBuilder()
                var currentEvent = ""
                var sawTerminal = false
                var finishReason = ""
                var sseErrorResult: HttpCallResult? = null
                BoundedSseReader(stream).use { reader ->
                    while (true) {
                        if (job?.isActive == false) throw CancellationException("SSE stream cancelled")
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) {
                            currentEvent = ""
                            continue
                        }
                        if (trimmed.startsWith("event:")) {
                            currentEvent = trimmed.removePrefix("event:").trim()
                            continue
                        }
                        if (!trimmed.startsWith("data:")) continue
                        val data = trimmed.removePrefix("data:").trim()
                        if (data == "[DONE]") {
                            sawTerminal = true
                            break
                        }
                        if (data.isEmpty()) continue
                        val obj = JsonPathExtractor.parseOrNull(data) as? JsonObject
                        val isErrorEvent = currentEvent.equals("error", ignoreCase = true) ||
                            (obj != null && (
                                (obj["type"] as? JsonPrimitive)?.contentOrNull.equals("error", ignoreCase = true) ||
                                    when (val err = obj["error"]) {
                                        null, is JsonNull -> false
                                        is JsonPrimitive -> {
                                            val c = err.contentOrNull.orEmpty()
                                            c.isNotBlank() && !c.equals("false", ignoreCase = true)
                                        }
                                        is JsonObject -> err.isNotEmpty()
                                        is JsonArray -> err.isNotEmpty()
                                    }
                                ))
                        if (isErrorEvent) {
                            val redacted = SecretRedactor.redactKnown(data, *credentials)
                            val errJson = JsonPathExtractor.parseOrNull(redacted)
                                ?: buildJsonObject { put("message", redacted.take(300)) }
                            sseErrorResult = HttpCallResult(
                                code = resp.code,
                                isSuccessful = false,
                                body = redacted,
                                parsedJson = errJson,
                                retryAfterMs = null
                            )
                            break
                        }
                        requireNotNull(obj) { "SSE 数据帧损坏，已停止写入" }
                        if (obj.hasRefusal()) {
                            finishReason = "refusal"
                            break
                        }
                        val delta = when (protocol) {
                            ScriptChatProtocol.ANTHROPIC -> {
                                when ((obj["type"] as? JsonPrimitive)?.contentOrNull?.lowercase()) {
                                    "message_stop" -> {
                                        sawTerminal = true
                                        break
                                    }
                                    "message_delta" -> {
                                        val reason = (obj["delta"] as? JsonObject)?.get("stop_reason") as? JsonPrimitive
                                        reason?.contentOrNull?.takeIf { it.isNotBlank() }?.let { finishReason = it }
                                        ""
                                    }
                                    "content_block_delta" -> {
                                        val d = obj["delta"] as? JsonObject
                                        if ((d?.get("type") as? JsonPrimitive)?.contentOrNull == "text_delta") {
                                            (d["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        } else ""
                                    }
                                    "content_block_start" -> {
                                        val cb = obj["content_block"] as? JsonObject
                                        if ((cb?.get("type") as? JsonPrimitive)?.contentOrNull == "text") {
                                            (cb["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                                        } else ""
                                    }
                                    else -> ""
                                }
                            }
                            ScriptChatProtocol.GEMINI -> extractGeminiSseChunk(obj) { reason ->
                                if (reason.isNotBlank()) finishReason = reason
                            }
                            else -> {
                                val first = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                                val reason = first?.get("finish_reason") as? JsonPrimitive
                                reason?.contentOrNull?.takeIf { it.isNotBlank() }?.let { finishReason = it }
                                val d = (first?.get("delta") as? JsonObject) ?: (first?.get("message") as? JsonObject)
                                if (d?.hasRefusal() == true) finishReason = "refusal"
                                (d?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty()
                            }
                        }
                        if (isScriptBlockedReason(finishReason)) break
                        assembled.append(delta)
                    }
                }
                sseErrorResult?.let { return@executeCancellable it }
                val incomplete = finishReason.isBlank() && !sawTerminal
                val empty = assembled.isBlank() && !isScriptBlockedReason(finishReason)
                if (incomplete || empty) {
                    val streamError = if (empty) "SSE 流未返回有效文本内容" else "SSE 流意外结束，缺少结束标记"
                    return@executeCancellable HttpCallResult(
                        code = resp.code,
                        isSuccessful = false,
                        body = streamError,
                        parsedJson = buildJsonObject { put("message", streamError) },
                        retryAfterMs = null
                    )
                }
                val syntheticJson = when (protocol) {
                    ScriptChatProtocol.ANTHROPIC -> buildJsonObject {
                        if (finishReason.isNotBlank()) put("stop_reason", finishReason)
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", assembled.toString())
                            })
                        })
                    }
                    ScriptChatProtocol.GEMINI -> buildJsonObject {
                        put("candidates", buildJsonArray {
                            add(buildJsonObject {
                                if (finishReason.isNotBlank()) put("finishReason", finishReason)
                                put("content", buildJsonObject {
                                    put("role", "model")
                                    put("parts", buildJsonArray {
                                        add(buildJsonObject { put("text", assembled.toString()) })
                                    })
                                })
                            })
                        })
                    }
                    else -> buildJsonObject {
                        put("choices", buildJsonArray {
                            add(buildJsonObject {
                                if (finishReason.isNotBlank()) put("finish_reason", finishReason)
                                put("message", buildJsonObject {
                                    put("role", "assistant")
                                    put("content", assembled.toString())
                                })
                            })
                        })
                    }
                }
                HttpCallResult(
                    code = resp.code,
                    isSuccessful = true,
                    body = syntheticJson.toString(),
                    parsedJson = syntheticJson,
                    retryAfterMs = null
                )
            }
        }
    }

    private fun extractGeminiSseChunk(obj: JsonObject, onFinishReason: (String) -> Unit): String {
        val blockReason = (obj["promptFeedback"] as? JsonObject)
            ?.get("blockReason")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.trim()
            .orEmpty()
        if (blockReason.isNotEmpty()) {
            onFinishReason(blockReason)
            return ""
        }
        val first = (obj["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return ""
        val reason = (first["finishReason"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (reason.isNotEmpty()) onFinishReason(reason)
        val parts = (first["content"] as? JsonObject)?.get("parts") as? JsonArray ?: return ""
        return parts.mapNotNull { element ->
            val part = element as? JsonObject ?: return@mapNotNull null
            if ((part["thought"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            (part["text"] as? JsonPrimitive)?.contentOrNull
        }.joinToString("")
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        sameOriginOnly: Boolean = true
    ): HttpCallResult = executeCall(url, headers, null, sameOriginOnly)

    internal suspend fun <T> executeCancellable(
        request: Request,
        client: OkHttpClient? = null,
        timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS,
        streaming: Boolean = false,
        block: (Response) -> T
    ): T {
        val isModelPost = request.method == "POST" && client == null
        val transport = client ?: if (isModelPost) submissionClient.withModelTimeouts(timeoutSec, streaming) else httpClient
        val call = transport.newCall(request)
        val submission = if (request.method == "POST") coroutineContext[ModelSubmission] else null
        submission?.begin(request)
        return try {
            call.readCancellable { response ->
                if (request.method == "POST" && response.request.method != "POST") {
                    throw IOException("模型请求被重定向为非提交请求，已停止重试")
                }
                submission?.received(response.code)
                block(response)
            }
        } catch (error: IOException) {
            throw if (isModelPost) error.modelFailure() else error
        }
    }

    internal fun sameOriginRequestBuilder(url: String): Request.Builder = requestBuilder(url, sameOriginOnly = true)

    private fun requestBuilder(url: String, sameOriginOnly: Boolean): Request.Builder {
        val builder = Request.Builder().url(url)
        if (sameOriginOnly) builder.tag(TrustedOrigin::class.java, TrustedOrigin(builder.build().url))
        return builder
    }

    private suspend fun executeCall(
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
        sameOriginOnly: Boolean,
        timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS
    ): HttpCallResult =
        withContext(Dispatchers.IO) {
            val credentials = SecretRedactor.credentials(headers)
            withRedactedErrors(*credentials) {
                val builder = requestBuilder(url, sameOriginOnly)
                if (bodyJson != null) {
                    builder.post(bodyJson.toRequestBody(jsonMediaType)).header("Content-Type", "application/json")
                }
                headers.forEach { (key, value) ->
                    if (key.isNotBlank()) builder.header(key.trim(), value.trim())
                }
                executeCancellable(builder.build(), timeoutSec = timeoutSec) { resp ->
                    val raw = resp.body?.boundedText().orEmpty()
                    val body = if (resp.isSuccessful) raw else SecretRedactor.redactKnown(raw, *credentials)
                    HttpCallResult(
                        code = resp.code,
                        isSuccessful = resp.isSuccessful,
                        body = body,
                        parsedJson = JsonPathExtractor.parseOrNull(body),
                        retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
                    )
                }
            }
        }

    fun normalizeBaseUrl(baseUrl: String): String = baseUrl.trim().trimEnd('/')

    internal fun stripPathSuffix(baseUrl: String, suffix: String): String {
        val clean = normalizeBaseUrl(baseUrl)
        val cleanSuffix = suffix.trimEnd('/')
        return if (cleanSuffix.isNotEmpty() && clean.endsWith(cleanSuffix, ignoreCase = true)) {
            clean.dropLast(cleanSuffix.length).trimEnd('/')
        } else {
            clean
        }
    }

    fun extractErrorMessage(result: HttpCallResult): String {
        val fromJson = JsonPathExtractor.firstNonBlank(
            result.parsedJson,
            "error.message",
            "message",
            "msg",
            "base_resp.status_msg",
            "output.message",
            "detail"
        )
        val rawMessage = when {
            result.code == 504 || result.code == 524 -> "HTTP ${result.code} 网关等待上游服务超时，请检查中转服务或模型服务端。${fromJson.take(240)}"
            fromJson.isNotBlank() -> "HTTP ${result.code}: $fromJson"
            result.body.isNotBlank() -> "HTTP ${result.code}: ${redactSensitiveText(result.body).take(240)}"
            else -> "HTTP ${result.code}"
        }
        return SecretRedactor.redact(rawMessage)
    }

    suspend fun probeEndpoint(
        url: String,
        headers: Map<String, String>,
        sameOriginOnly: Boolean = true
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val credentials = SecretRedactor.credentials(headers)
        try {
            val builder = requestBuilder(url, sameOriginOnly).get()
            headers.forEach { (k, v) ->
                if (k.isNotBlank()) {
                    builder.header(k.trim(), v.trim())
                }
            }
            executeCancellable(builder.build()) { resp ->
                val latency = System.currentTimeMillis() - start
                val body = resp.body?.boundedText().orEmpty()
                // 200..299 or 400/404/405/422 indicates reachable endpoint + valid auth if not 401/403
                val authOk = resp.code != 401 && resp.code != 403
                val reachable = resp.isSuccessful || (authOk && resp.code in listOf(400, 404, 405, 422))
                val msg = when {
                    resp.isSuccessful -> "连接成功 (${latency}ms)"
                    resp.code == 401 || resp.code == 403 -> "鉴权失败 HTTP ${resp.code}：请检查 API Key"
                    reachable -> "端点可达 (${latency}ms, HTTP ${resp.code})"
                    else -> "连接异常 HTTP ${resp.code}: ${SecretRedactor.redactKnown(body, *credentials).take(120)}"
                }
                ConnectionTestResult(
                    success = reachable,
                    httpCode = resp.code,
                    message = msg,
                    latencyMs = latency
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IllegalArgumentException) {
            ConnectionTestResult(
                success = false,
                httpCode = 0,
                message = "无效的端点配置，请检查地址与鉴权头",
                latencyMs = System.currentTimeMillis() - start
            )
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Probe cancelled", e)
            }
            ConnectionTestResult(
                success = false,
                httpCode = 0,
                message = "网络不可达: ${SecretRedactor.redactKnown(e.message ?: "IOException", *credentials)}",
                latencyMs = System.currentTimeMillis() - start
            )
        }
    }

    companion object {
        const val MIN_RETRY_AFTER_MS = 500L
        const val MAX_RETRY_AFTER_MS = 60_000L

        fun parseRetryAfterMs(headerValue: String?, nowMs: Long = System.currentTimeMillis()): Long? {
            val trimmed = headerValue?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val rawMs = trimmed.toLongOrNull()?.let { seconds ->
                if (seconds < 0L) return null
                if (seconds > Long.MAX_VALUE / 1_000L) {
                    MAX_RETRY_AFTER_MS
                } else {
                    seconds * 1_000L
                }
            } ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { seconds ->
                if (seconds < 0.0) return null
                val millis = seconds * 1_000.0
                if (millis >= MAX_RETRY_AFTER_MS.toDouble()) {
                    MAX_RETRY_AFTER_MS
                } else {
                    millis.toLong()
                }
            } ?: runCatching {
                (java.time.ZonedDateTime.parse(trimmed, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant().toEpochMilli() - nowMs).coerceAtLeast(0L)
            }.getOrNull() ?: return null
            return rawMs.coerceIn(MIN_RETRY_AFTER_MS, MAX_RETRY_AFTER_MS)
        }
    }
}

class AdapterException(
    val httpCode: Int,
    message: String,
    rawBody: String = "",
    val retryAfterMs: Long? = null,
    val resultFileLookup: Boolean = false
) : Exception(redactSensitiveText(message)) {
    override val message: String = redactSensitiveText(message)
    val rawBody: String = redactSensitiveText(rawBody).take(4096)
}

