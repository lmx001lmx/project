package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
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
        """(?i)([?&](?:[^=&\s]*(?:signature|token|key|auth)[^=&\s]*)=)([^&#\s]+)"""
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
    val httpClient: OkHttpClient,
    val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun postJson(
        url: String,
        bodyJson: String,
        headers: Map<String, String> = emptyMap()
    ): HttpCallResult = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
        headers.forEach { (k, v) ->
            if (k.isNotBlank()) {
                builder.header(k.trim(), v.trim())
            }
        }
        executeCall(builder.build())
    }

    suspend fun get(
        url: String,
        headers: Map<String, String> = emptyMap()
    ): HttpCallResult = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) ->
            if (k.isNotBlank()) {
                builder.header(k.trim(), v.trim())
            }
        }
        executeCall(builder.build())
    }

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

    private suspend fun executeCall(request: Request): HttpCallResult {
        return executeCancellable(request) { resp ->
            val raw = resp.body?.string().orEmpty()
            HttpCallResult(
                code = resp.code,
                isSuccessful = resp.isSuccessful,
                body = raw,
                parsedJson = JsonPathExtractor.parseOrNull(raw),
                retryAfterMs = parseRetryAfterMs(resp.header("Retry-After"))
            )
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
            result.body.isNotBlank() -> "HTTP ${result.code}: ${result.body.take(240)}"
            else -> "HTTP ${result.code}"
        }
        return SecretRedactor.redact(rawMessage)
    }

    suspend fun probeEndpoint(
        url: String,
        headers: Map<String, String>
    ): ConnectionTestResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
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
                    else -> "连接异常 HTTP ${resp.code}: ${SecretRedactor.redact(body).take(120)}"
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
                message = "无效的端点配置: ${SecretRedactor.redact(e.message ?: "IllegalArgumentException")}",
                latencyMs = System.currentTimeMillis() - start
            )
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Probe cancelled", e)
            }
            ConnectionTestResult(
                success = false,
                httpCode = 0,
                message = "网络不可达: ${SecretRedactor.redact(e.message ?: "IOException")}",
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
