package com.huangguo.drama.data.remote

import com.huangguo.drama.comic.ComicPublishManifest
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.media.moveFileAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/** Optional coroutine context carrying panel metadata, typed reference bindings, and dual-character regional hints for ComfyUI. */
class ComfyUiPanelContext(
    val panelIndex: Int = 0,
    val characterNames: List<String> = emptyList(),
    val bindings: List<com.huangguo.drama.comic.ComicImageBinding> = emptyList(),
    val filenamePrefix: String = "huangguo_comic",
    val styleSnapshot: com.huangguo.drama.comic.ComicStyleSnapshot? = null,
    val regionalSubjectAPrompt: String = "",
    val regionalSubjectBPrompt: String = "",
    val regionalModeOverride: com.huangguo.drama.domain.model.ComfyUiRegionalMode? = null,
    val regionalCharacterAImagePath: String? = null,
    val regionalCharacterBImagePath: String? = null,
    val structuredDirectorTags: List<String> = emptyList(),
    val structuredDirectorNegatives: List<String> = emptyList(),
    val wardrobeState: String = ""
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ComfyUiPanelContext>
}

data class ComfyUiUploadResult(
    val name: String,
    val subfolder: String = "",
    val type: String = "input"
) {
    fun wireImageName(): String = if (subfolder.isBlank()) name else "$subfolder/$name"
}

class ComfyUiImageClient(
    private val support: HttpAdapterSupport,
    private val circuitBreaker: ProviderCircuitBreaker? = null
) {

    suspend fun probe(config: ImageModelConfig): ConnectionTestResult {
        val base = normalizedRoot(config.baseUrl)
            ?: return ConnectionTestResult(false, 0, "ComfyUI Base URL 无效，请填写 http:// 或 https:// 地址", 0L)
        val headers = authHeaders(config.apiKey)
        val result = support.probeEndpoint("$base/system_stats", headers, sameOriginOnly = true)
        if (!result.success) return result
        return ConnectionTestResult(
            success = true,
            httpCode = result.httpCode,
            message = "ComfyUI 在线 (${result.latencyMs}ms)",
            latencyMs = result.latencyMs
        )
    }

    suspend fun uploadImage(
        config: ImageModelConfig,
        file: File,
        subfolder: String = "huangguo"
    ): ComfyUiUploadResult = withContext(Dispatchers.IO) {
        val base = requireRoot(config.baseUrl)
        require(file.isFile && file.length() > 0L) { "待上传参考图不存在或为空：${file.name}" }
        val mime = when (com.huangguo.drama.comic.ComicExporter.imageExtension(file) ?: file.extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "image/png"
        }
        val safeName = file.name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "ref.png" }
        val contentPrefix = ComicPublishManifest.sha256Hex(file).take(12)
        val uploadName = "${contentPrefix}_$safeName"
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("image", uploadName, file.asRequestBody(mime.toMediaTypeOrNull()))
            .addFormDataPart("overwrite", "true")
            .addFormDataPart("type", "input")
            .apply {
                if (subfolder.isNotBlank()) addFormDataPart("subfolder", subfolder.trim())
            }
            .build()

        val headers = authHeaders(config.apiKey)
        withRedactedErrors(config.apiKey) {
            val request = support.sameOriginRequestBuilder("$base/upload/image")
                .post(body)
                .apply {
                    headers.forEach { (k, v) -> header(k, v) }
                }
                .build()
            support.executeCancellable(request, support.httpClient) { resp ->
                val raw = resp.body?.boundedText().orEmpty()
                val redacted = if (resp.isSuccessful) raw else SecretRedactor.redactKnown(raw, config.apiKey)
                if (!resp.isSuccessful) {
                    throw AdapterException(resp.code, "ComfyUI 上传参考图失败 HTTP ${resp.code}: ${redacted.take(200)}")
                }
                val parsed = JsonPathExtractor.parseOrNull(redacted) as? JsonObject
                    ?: throw AdapterException(resp.code, "ComfyUI 上传响应非 JSON 对象")
                val name = (parsed["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) {
                    throw AdapterException(resp.code, "ComfyUI 上传响应缺少图片文件名")
                }
                val folder = (parsed["subfolder"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val type = (parsed["type"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "input" }
                ComfyUiUploadResult(name = name, subfolder = folder, type = type)
            }
        }
    }

    suspend fun generate(
        config: ImageModelConfig,
        compiled: ComfyUiCompiledWorkflow,
        outputFile: File
    ): GeneratedKeyframeResult {
        val base = requireRoot(config.baseUrl)
        val headers = authHeaders(config.apiKey)
        val payload = buildJsonObject {
            put("prompt", compiled.promptGraph)
            put("client_id", compiled.clientId)
        }.toString()

        return withRedactedErrors(config.apiKey) {
            val submitResp = postImageSubmissionWithRetry(
                config = config,
                support = support,
                circuitBreaker = circuitBreaker,
                retryBudget = PaidRetryBudget(config.effectiveMaxRetries())
            ) {
                support.postJson("$base/prompt", payload, headers, sameOriginOnly = true, timeoutSec = config.timeoutSec)
            }
            if (!submitResp.isSuccessful) {
                val errDetail = extractComfyError(submitResp)
                throw AdapterException(submitResp.code, "ComfyUI 提交任务失败: $errDetail")
            }
            val submitJson = submitResp.parsedJson as? JsonObject
                ?: throw AdapterException(submitResp.code, "ComfyUI /prompt 返回非 JSON 对象")
            val nodeErrors = submitJson["node_errors"] as? JsonObject
            if (nodeErrors != null && nodeErrors.isNotEmpty()) {
                throw AdapterException(
                    submitResp.code,
                    "ComfyUI 工作流节点报错：${redactSensitiveText(nodeErrors.toString()).take(240)}"
                )
            }
            val promptId = (submitJson["prompt_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (promptId.isEmpty()) {
                throw AdapterException(submitResp.code, "ComfyUI /prompt 响应缺少 prompt_id")
            }

            val pollIntervalMs = config.comfyUi.pollIntervalMs.coerceIn(200L, 5000L)
            val maxAttempts = config.comfyUi.maxPollAttempts.coerceIn(5, 600)
            val outputRef = try {
                pollForOutputImage(base, headers, promptId, compiled.saveImageNodeId, pollIntervalMs, maxAttempts)
            } catch (ce: CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) {
                    releaseGpuBestEffort(base, headers, promptId)
                }
                throw ce
            } catch (err: AdapterException) {
                if (err.httpCode == 408) {
                    withContext(NonCancellable + Dispatchers.IO) {
                        releaseGpuBestEffort(base, headers, promptId)
                    }
                }
                throw err
            }

            downloadOutputImage(base, headers, outputRef, outputFile, maxRetries = config.effectiveMaxRetries())
            val notice = buildString {
                if (compiled.appliedFeatures.isNotEmpty()) {
                    append("ComfyUI: ${compiled.appliedFeatures.joinToString(", ")}")
                }
                if (compiled.notices.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(compiled.notices.joinToString("；"))
                }
            }
            GeneratedKeyframeResult(
                localFile = outputFile,
                remoteUrl = "",
                usedRemote = true,
                editNotice = notice
            )
        }
    }

    private data class OutputImageRef(val filename: String, val subfolder: String, val type: String)

    private suspend fun pollForOutputImage(
        base: String,
        headers: Map<String, String>,
        promptId: String,
        preferredSaveNodeId: String,
        pollIntervalMs: Long,
        maxAttempts: Int
    ): OutputImageRef {
        val historyUrl = base.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("history")
            .addPathSegment(promptId)
            .build()
            .toString()
        var transientErrors = 0
        for (attempt in 1..maxAttempts) {
            coroutineContext.ensureActive()
            val resp = support.get(historyUrl, headers, sameOriginOnly = true)
            if (resp.code == 429 || resp.code in 500..599) {
                transientErrors++
                if (transientErrors > 5) {
                    throw AdapterException(resp.code, "ComfyUI 轮询连续异常 HTTP ${resp.code}")
                }
                delay(pollIntervalMs)
                continue
            }
            if (!resp.isSuccessful) {
                throw AdapterException(resp.code, "ComfyUI 查询历史失败: ${extractComfyError(resp)}")
            }
            transientErrors = 0
            val root = resp.parsedJson as? JsonObject
            val entry = root?.get(promptId) as? JsonObject
            if (entry != null) {
                val status = entry["status"] as? JsonObject
                val statusStr = (status?.get("status_str") as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (statusStr.equals("error", ignoreCase = true)) {
                    val detail = status?.get("messages")?.toString().orEmpty()
                    throw AdapterException(500, "ComfyUI 生成失败: ${redactSensitiveText(detail).take(220)}")
                }
                val isCompleted = (status?.get("completed") as? JsonPrimitive)?.contentOrNull.equals("true", true)
                val outputs = entry["outputs"] as? JsonObject
                if (outputs != null) {
                    extractOutputImage(outputs, preferredSaveNodeId, allowTempFallback = isCompleted)?.let { return it }
                    if (isCompleted) {
                        throw AdapterException(500, "ComfyUI 任务已完成，但未返回任何输出图片")
                    }
                }
            }
            if (attempt < maxAttempts) delay(pollIntervalMs)
        }
        throw AdapterException(408, "ComfyUI 生成轮询超时 (promptId=$promptId)")
    }

    private fun extractOutputImage(
        outputs: JsonObject,
        preferredNodeId: String,
        allowTempFallback: Boolean
    ): OutputImageRef? {
        val candidateNodes = buildList {
            if (preferredNodeId.isNotBlank() && outputs.containsKey(preferredNodeId)) {
                outputs[preferredNodeId]?.let { add(it) }
            }
            outputs.forEach { (id, value) -> if (id != preferredNodeId) add(value) }
        }
        fun toImageRef(element: kotlinx.serialization.json.JsonElement): OutputImageRef? {
            val imgObj = element as? JsonObject ?: return null
            val filename = (imgObj["filename"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (filename.isEmpty()) return null
            val subfolder = (imgObj["subfolder"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val type = (imgObj["type"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "output" }
            return OutputImageRef(filename, subfolder, type)
        }
        // Prefer real SaveImage outputs (type == "output") across all nodes before falling back to PreviewImage temp files.
        for (node in candidateNodes) {
            val images = (node as? JsonObject)?.get("images") as? JsonArray ?: continue
            val outputImg = images.firstOrNull {
                ((it as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull == "output"
            } ?: continue
            toImageRef(outputImg)?.let { return it }
        }
        if (!allowTempFallback) return null
        for (node in candidateNodes) {
            val images = (node as? JsonObject)?.get("images") as? JsonArray ?: continue
            for (img in images) {
                toImageRef(img)?.let { return it }
            }
        }
        return null
    }

    private suspend fun downloadOutputImage(
        base: String,
        headers: Map<String, String>,
        ref: OutputImageRef,
        outputFile: File,
        maxRetries: Int = ImageModelConfig.DEFAULT_MAX_RETRIES
    ) = withContext(Dispatchers.IO) {
        val viewUrl = base.toHttpUrlOrNull()!!.newBuilder()
            .addPathSegment("view")
            .addQueryParameter("filename", ref.filename)
            .addQueryParameter("subfolder", ref.subfolder)
            .addQueryParameter("type", ref.type)
            .build()
        outputFile.parentFile?.mkdirs()
        val retries = maxRetries.coerceIn(0, ImageModelConfig.MAX_RETRIES_LIMIT)
        for (attempt in 0..retries) {
            coroutineContext.ensureActive()
            val tmp = File.createTempFile(".comfy_", ".tmp", outputFile.parentFile)
            try {
                val request = support.sameOriginRequestBuilder(viewUrl.toString())
                    .get()
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .build()
                support.executeCancellable(request, support.httpClient) { resp ->
                    if (!resp.isSuccessful) {
                        throw AdapterException(resp.code, "ComfyUI 下载成图失败 HTTP ${resp.code}")
                    }
                    val body = resp.body ?: throw AdapterException(resp.code, "ComfyUI 成图响应为空")
                    if (tmp.outputStream().use { body.copyBounded(it, IMAGE_LIMIT) } == 0L) {
                        throw AdapterException(resp.code, "ComfyUI 成图字节为空")
                    }
                }
                if (com.huangguo.drama.comic.ComicExporter.imageExtension(tmp) == null) {
                    throw AdapterException(200, "ComfyUI 返回的成图不是有效的 PNG/JPG/WEBP 图片")
                }
                moveFileAtomically(tmp, outputFile)
                return@withContext
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                val retryable = when (error) {
                    is ResponseTooLargeException -> false
                    is IOException -> true
                    is AdapterException -> error.httpCode == 408 || error.httpCode == 429 || error.httpCode in 500..599
                    else -> false
                }
                if (!retryable || attempt == retries) throw error
            } finally {
                tmp.delete()
            }
            delay(500L * (attempt + 1))
        }
    }

    private suspend fun releaseGpuBestEffort(base: String, headers: Map<String, String>, promptId: String) {
        runCatching { interruptBestEffort(base, headers, promptId) }
        runCatching { deleteQueuedPromptBestEffort(base, headers, promptId) }
    }

    private suspend fun deleteQueuedPromptBestEffort(base: String, headers: Map<String, String>, promptId: String) =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject {
                put("delete", JsonArray(listOf(JsonPrimitive(promptId))))
            }.toString()
            val request = support.sameOriginRequestBuilder("$base/queue")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            val shortClient = support.httpClient.newBuilder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            shortClient.newCall(request).execute().use { /* best-effort queue cleanup */ }
        }

    private suspend fun interruptBestEffort(base: String, headers: Map<String, String>, promptId: String) =
        withContext(Dispatchers.IO) {
            val payload = buildJsonObject { put("prompt_id", promptId) }.toString()
            val request = support.sameOriginRequestBuilder("$base/interrupt")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            val shortClient = support.httpClient.newBuilder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            shortClient.newCall(request).execute().use { /* best-effort interrupt */ }
        }

    private fun extractComfyError(result: HttpCallResult): String {
        val obj = result.parsedJson as? JsonObject
        val msg = obj?.get("error")?.let { err ->
            when (err) {
                is JsonObject -> (err["message"] as? JsonPrimitive)?.contentOrNull
                    ?: (err["type"] as? JsonPrimitive)?.contentOrNull
                is JsonPrimitive -> err.contentOrNull
                else -> null
            }
        }.orEmpty()
        return if (msg.isNotBlank()) "HTTP ${result.code}: ${redactSensitiveText(msg).take(220)}"
        else support.extractErrorMessage(result)
    }

    private fun normalizedRoot(raw: String): String? {
        val clean = raw.trim().trimEnd('/')
        if (clean.isEmpty() || clean.any(Char::isWhitespace)) return null
        val parsed = clean.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        return clean
    }

    private fun requireRoot(raw: String): String =
        normalizedRoot(raw) ?: throw AdapterException(0, "ComfyUI Base URL 格式无效，请填写 http:// 或 https:// 地址")

    private fun authHeaders(apiKey: String): Map<String, String> {
        val clean = apiKey.trim()
        return if (clean.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $clean")
    }
}
