package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.lanOnlyCleartext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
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
        is AdapterException -> AdapterException(e.httpCode, message, SecretRedactor.redactKnown(e.rawBody, *credentials), e.retryAfterMs)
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

interface VideoModelAdapter {
    val providerType: VideoProviderType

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

class HttpAdapterSupport(
    httpClient: OkHttpClient,
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    val httpClient = httpClient.newBuilder().lanOnlyCleartext().build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun postJson(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap()
    ): HttpCallResult = executeCall(url, headers, bodyJson)

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): HttpCallResult = executeCall(url, headers, null)

    internal suspend fun <T> executeCancellable(
        request: Request,
        client: OkHttpClient = httpClient,
        block: (Response) -> T
    ): T {
        val call = client.newCall(request)
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        return try {
            call.execute().use(block)
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("HTTP request cancelled", e)
            }
            throw e
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun executeCall(url: String, headers: Map<String, String>, bodyJson: String?): HttpCallResult =
        withContext(Dispatchers.IO) {
            val credentials = SecretRedactor.credentials(headers)
            withRedactedErrors(*credentials) {
                val builder = Request.Builder().url(url)
                if (bodyJson != null) {
                    builder.post(bodyJson.toRequestBody(jsonMediaType)).header("Content-Type", "application/json")
                }
                headers.forEach { (key, value) ->
                    if (key.isNotBlank()) builder.header(key.trim(), value.trim())
                }
                executeCancellable(builder.build()) { resp ->
                    val raw = resp.body?.string().orEmpty()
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
        headers: Map<String, String>
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val credentials = SecretRedactor.credentials(headers)
        try {
            val builder = Request.Builder().url(url).get()
            headers.forEach { (k, v) ->
                if (k.isNotBlank()) {
                    builder.header(k.trim(), v.trim())
                }
            }
            executeCancellable(builder.build()) { resp ->
                val latency = System.currentTimeMillis() - start
                val body = resp.body?.string().orEmpty()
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
    override val message: String,
    val rawBody: String = "",
    val retryAfterMs: Long? = null
) : Exception(message)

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
