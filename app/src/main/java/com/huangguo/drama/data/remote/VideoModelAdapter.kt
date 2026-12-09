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

data class HttpCallResult(
    val code: Int,
    val isSuccessful: Boolean,
    val body: String,
    val parsedJson: JsonElement?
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
                parsedJson = JsonPathExtractor.parseOrNull(raw)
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
        return when {
            fromJson.isNotBlank() -> "HTTP ${result.code}: $fromJson"
            result.body.isNotBlank() -> "HTTP ${result.code}: ${result.body.take(240)}"
            else -> "HTTP ${result.code}"
        }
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
                    else -> "连接异常 HTTP ${resp.code}: ${body.take(120)}"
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
                message = "无效的端点配置: ${e.message ?: "IllegalArgumentException"}",
                latencyMs = System.currentTimeMillis() - start
            )
        } catch (e: IOException) {
            if (!coroutineContext.isActive) {
                throw CancellationException("Probe cancelled", e)
            }
            ConnectionTestResult(
                success = false,
                httpCode = 0,
                message = "网络不可达: ${e.message ?: "IOException"}",
                latencyMs = System.currentTimeMillis() - start
            )
        }
    }
}

class AdapterException(
    val httpCode: Int,
    override val message: String,
    val rawBody: String = ""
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
