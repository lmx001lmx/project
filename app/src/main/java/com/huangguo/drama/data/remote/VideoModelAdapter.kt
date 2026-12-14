package com.huangguo.drama.data.remote

import com.huangguo.drama.data.LocalLipSyncInput
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.lanOnlyCleartext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8
import okio.HashingSink
import okio.blackholeSink
import okio.buffer
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

object SecretRedactor {
    private const val REDACTED = "[REDACTED]"

    private val BEARER_REGEX = Regex(
        """(?i)\b(Bearer)\s+([A-Za-z0-9._~+/=-]{6,})"""
    )

    private val JSON_SECRET_FIELD_REGEX = Regex(
        """(?i)("([^"]*(?:api[_-]?key|secret|token|authorization)[^"]*)"\s*:\s*")([^"\\]+(?:\\.[^"\\]*)*)(")"""
    )

    private val URL_QUERY_SECRET_REGEX = Regex(
        """(?i)([?&](?:[^=&\s]*(?:signature|token|key|auth|secret)[^=&\s]*|sig)=)([^&#\s]+)"""
    )

    private val STANDALONE_TOKEN_REGEX = Regex(
        """(?<![A-Za-z0-9_-])(?:sk-[A-Za-z0-9._-]{8,}|ak-[A-Za-z0-9._-]{8,}|eyJ[A-Za-z0-9_-]{8,}(?:\.[A-Za-z0-9_-]+)*)"""
    )

    fun redact(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = raw
        result = BEARER_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $REDACTED"
        }
        result = JSON_SECRET_FIELD_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED${match.groupValues[4]}"
        }
        result = URL_QUERY_SECRET_REGEX.replace(result) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        result = STANDALONE_TOKEN_REGEX.replace(result, REDACTED)
        return result
    }

    // A provider may echo a bare credential with no recognizable prefix or field name.
    // Replace it before truncation or pattern matching can leave fragments behind.
    internal fun redactKnown(raw: String, vararg credentials: String): String {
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

    internal fun credentials(headers: Map<String, String>): Array<String> = headers.mapNotNull { (name, value) ->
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

internal fun requireRemoteVideoUrl(raw: String): String {
    val url = raw.trim()
    if ((!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) ||
        url.toHttpUrlOrNull() == null
    ) {
        throw AdapterException(200, "远端视频下载地址无效，仅支持 http(s):// 地址")
    }
    return url
}

/**
 * 校验一个“并非由本地拼出来”的 URL 与可信基址同主机，然后才允许携带认证头访问。
 *
 * 轮询地址可能来自服务端响应，也可能来自历史记录（数据库/备份）。OkHttp 在跨主机重定向时
 * 只会剥离标准 `Authorization`，自定义的 `X-Api-Key` 之类认证头会原样转发，因此必须在
 * 发请求之前按主机做边界校验。
 *
 * @throws AdapterException URL 非法或指向其他主机。
 */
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

interface VideoModelAdapter {
    val providerType: VideoProviderType

    /**
     * 返回该适配器真正会发送给供应商的时长（秒）。
     *
     * 预算预留、硬停校验、账本与 Take 费用说明都必须使用这个数值，否则本地估算会低于
     * 实际发出的请求（例如按 6 秒估算、实际发送 10 秒档位）。实现必须与 [submitTask]
     * 写入请求体的时长保持同一份逻辑，避免两处漂移。
     */
    fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        requestedSeconds.coerceAtLeast(1)

    suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission

    suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult

    suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult
}

/** These adapters dispatch submitTask through HttpAdapterSupport, after local request validation. */
sealed interface HttpVideoModelAdapter : VideoModelAdapter

/** Run on the caller's IO thread so cleanup finishes before cancellation returns. */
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

internal fun OkHttpClient.forModelSubmissions(): OkHttpClient = newBuilder()
    .lanOnlyCleartext()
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
internal class ModelSubmission(
    private val beforeBackoff: suspend () -> Unit = {},
    private val beforePost: suspend (retry: Boolean) -> Unit
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ModelSubmission>

    private var started = false
    private var responseCode: Int? = null
    private val rejected: Boolean get() = responseCode?.let { (it in 400..499 && it != 408) || it == 503 } == true
    val unresolved: Boolean get() = started && !rejected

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
            val local = coroutineContext[LocalLipSyncInput]
            requestFingerprint = if (local == null) attemptFingerprint else
                "$endpoint\nlocal-lip-sync\n${local.audioHash}\n${local.videoUrl}".encodeUtf8().sha256().hex()
        }
        beforePost(started)
        coroutineContext.ensureActive()
        started = true
        responseCode = null
    }

    fun received(code: Int) { responseCode = code }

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
        .lanOnlyCleartext()
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val origin = request.tag(TrustedOrigin::class.java)
            if (origin != null && !hasSameOrigin(request.url, origin.url)) {
                throw IOException("已拒绝向其他站点转发带认证的请求")
            }
            chain.proceed(request)
        }
        .build()
    // A POST may already be billable when the connection fails or the server returns 408.
    private val submissionClient = this.httpClient.forModelSubmissions()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun postJson(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap(),
        sameOriginOnly: Boolean = true
    ): HttpCallResult = executeCall(url, headers, bodyJson, sameOriginOnly)

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        sameOriginOnly: Boolean = true
    ): HttpCallResult = executeCall(url, headers, null, sameOriginOnly)

    internal suspend fun <T> executeCancellable(
        request: Request,
        client: OkHttpClient = if (request.method == "POST") submissionClient else httpClient,
        block: (Response) -> T
    ): T {
        val call = client.newCall(request)
        val submission = if (request.method == "POST") coroutineContext[ModelSubmission] else null
        submission?.begin(request)
        return call.readCancellable { response ->
            if (request.method == "POST" && response.request.method != "POST") {
                throw IOException("模型请求被重定向为非提交请求，已停止重试")
            }
            submission?.received(response.code)
            block(response)
        }
    }

    private fun requestBuilder(url: String, sameOriginOnly: Boolean): Request.Builder {
        val builder = Request.Builder().url(url)
        if (sameOriginOnly) builder.tag(TrustedOrigin::class.java, TrustedOrigin(builder.build().url))
        return builder
    }

    private suspend fun executeCall(
        url: String,
        headers: Map<String, String>,
        bodyJson: String?,
        sameOriginOnly: Boolean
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
                executeCancellable(builder.build()) { resp ->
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

        internal fun parseRetryAfterMs(headerValue: String?): Long? {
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
            } ?: return null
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
) : Exception(SecretRedactor.redact(message)) {
    override val message: String = SecretRedactor.redact(message)
    val rawBody: String = SecretRedactor.redact(rawBody).take(4096)
}

class VideoModelAdapterRegistry(
    adapters: List<VideoModelAdapter>
) {
    private val map = adapters.associateBy { it.providerType }

    fun get(type: VideoProviderType): VideoModelAdapter =
        map[type] ?: error("No adapter registered for $type")

    fun getById(providerId: String): VideoModelAdapter {
        val type = VideoProviderType.entries.firstOrNull { it.id == providerId }
            ?: VideoProviderType.LOCAL_DEMO
        return get(type)
    }
}
