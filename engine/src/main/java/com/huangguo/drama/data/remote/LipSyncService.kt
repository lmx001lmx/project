package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class LipSyncService(
    private val support: HttpAdapterSupport,
    private val outputDir: File,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L }
) {

    private val lastDownloadTimestampMs = AtomicLong(0L)

    fun validateLipSyncInputs(
        videoUrl: String,
        audioUrl: String,
        durationSeconds: Int = 5,
        audioSizeBytes: Long? = null
    ): Result<Unit> {
        if (videoUrl.isBlank()) {
            return Result.failure(IllegalArgumentException("对口型视频 URL 不能为空，请先提供有效的 http(s):// 视频地址"))
        }
        if (!isValidHttpUrl(videoUrl)) {
            return Result.failure(IllegalArgumentException("对口型视频 URL 格式无效，仅支持合法的 http(s):// 地址"))
        }
        if (audioUrl.isBlank()) {
            return Result.failure(IllegalArgumentException("对口型音频 URL 不能为空，请先提供有效的 http(s):// 音频地址"))
        }
        if (!isValidHttpUrl(audioUrl)) {
            return Result.failure(IllegalArgumentException("对口型音频 URL 格式无效，仅支持合法的 http(s):// 地址"))
        }
        val audioExtension = extractUrlFileExtension(audioUrl)
        if (audioExtension != null && audioExtension !in SUPPORTED_AUDIO_EXTENSIONS) {
            return Result.failure(
                IllegalArgumentException(
                    "对口型音频扩展名不受支持（.$audioExtension），仅支持 ${SUPPORTED_AUDIO_EXTENSIONS.joinToString("/")}"
                )
            )
        }
        if (audioSizeBytes != null) {
            if (audioSizeBytes <= 0L) {
                return Result.failure(IllegalArgumentException("对口型音频文件不能为空（大小为 0 字节）"))
            }
            if (audioSizeBytes > MAX_AUDIO_FILE_BYTES) {
                return Result.failure(
                    IllegalArgumentException(
                        "对口型音频文件过大（${audioSizeBytes} 字节），单段上限为 ${MAX_AUDIO_FILE_BYTES / (1024 * 1024)} MB"
                    )
                )
            }
        }
        if (durationSeconds !in 1..60) {
            return Result.failure(
                IllegalArgumentException("对口型音画时长需在 1..60 秒范围内（当前为 ${durationSeconds} 秒）")
            )
        }
        return Result.success(Unit)
    }

    /**
     * 校验本地对口型音频文件：存在性、非空、大小上限与合法音频扩展名。
     */
    fun validateAudioFile(
        audioFile: File,
        maxSizeBytes: Long = MAX_AUDIO_FILE_BYTES
    ): Result<Unit> {
        if (!audioFile.exists() || !audioFile.isFile) {
            return Result.failure(IllegalArgumentException("对口型音频文件不存在或非普通文件: ${audioFile.path}"))
        }
        val sizeBytes = audioFile.length()
        if (sizeBytes <= 0L) {
            return Result.failure(IllegalArgumentException("对口型音频文件不能为空（大小为 0 字节）: ${audioFile.name}"))
        }
        if (sizeBytes > maxSizeBytes) {
            return Result.failure(
                IllegalArgumentException(
                    "对口型音频文件过大（${sizeBytes} 字节），上限为 ${maxSizeBytes} 字节: ${audioFile.name}"
                )
            )
        }
        val ext = audioFile.extension.trim().lowercase(Locale.ROOT)
        if (ext.isBlank() || ext !in SUPPORTED_AUDIO_EXTENSIONS) {
            return Result.failure(
                IllegalArgumentException(
                    "对口型音频扩展名不受支持（.${ext.ifBlank { "无扩展名" }}），仅支持 ${SUPPORTED_AUDIO_EXTENSIONS.joinToString("/")}"
                )
            )
        }
        return Result.success(Unit)
    }

    private fun extractUrlFileExtension(rawUrl: String): String? {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        val lastSegment = parsed.pathSegments.lastOrNull()?.trim().orEmpty()
        val dotIndex = lastSegment.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex >= lastSegment.lastIndex) return null
        return lastSegment.substring(dotIndex + 1).lowercase(Locale.ROOT)
    }

    private fun isValidHttpUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        return parsed.host.isNotBlank()
    }

    suspend fun applyLipSync(
        config: LipSyncModelConfig,
        videoUrl: String,
        audioUrl: String,
        shotId: String,
        pollIntervalMs: Long = 3000L,
        maxAttempts: Int = 60,
        audioDurationSeconds: Int = 5
    ): File {
        if (config.providerType == LipSyncProviderType.DISABLED) {
            throw IllegalStateException("对口型服务未启用")
        }
        validateLipSyncInputs(
            videoUrl = videoUrl,
            audioUrl = audioUrl,
            durationSeconds = audioDurationSeconds
        ).getOrThrow()
        val normalizedVideoUrl = videoUrl.trim()
        val normalizedAudioUrl = audioUrl.trim()

        return withRedactedErrors(config.apiKey, config.secondaryKey) {
            when (config.providerType) {
                LipSyncProviderType.KLING_LIPSYNC -> {
                    applyKlingLipSync(config, normalizedVideoUrl, normalizedAudioUrl, shotId, pollIntervalMs, maxAttempts)
                }

                LipSyncProviderType.MUSETALK_COMPAT -> {
                    applyMuseTalkCompat(config, normalizedVideoUrl, normalizedAudioUrl, shotId, pollIntervalMs, maxAttempts)
                }

                LipSyncProviderType.FAL_LATENTSYNC -> {
                    applyFalLatentSync(
                        config = config,
                        videoUrl = normalizedVideoUrl,
                        audioUrl = normalizedAudioUrl,
                        shotId = shotId,
                        pollIntervalMs = pollIntervalMs,
                        maxAttempts = maxAttempts,
                        audioDurationSeconds = audioDurationSeconds
                    )
                }

                LipSyncProviderType.DISABLED -> {
                    throw IllegalStateException("对口型服务未启用")
                }
            }
        }
    }

    private suspend fun applyFalLatentSync(
        config: LipSyncModelConfig,
        videoUrl: String,
        audioUrl: String,
        shotId: String,
        pollIntervalMs: Long,
        maxAttempts: Int,
        audioDurationSeconds: Int = 5
    ): File {
        validateLipSyncInputs(
            videoUrl = videoUrl,
            audioUrl = audioUrl,
            durationSeconds = audioDurationSeconds
        ).getOrThrow()

        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { LipSyncProviderType.FAL_LATENTSYNC.defaultBaseUrl },
            "/fal-ai/latentsync"
        )
        val endpoint = "$root/fal-ai/latentsync"
        val headers = mapOf("Authorization" to "Key ${config.apiKey.trim()}")

        val submitBody = buildJsonObject {
            put("video_url", videoUrl.trim())
            put("audio_url", audioUrl.trim())
        }.toString()

        val submitResp = postJsonSafe(endpoint, submitBody, headers, "fal.ai LatentSync")
        if (!submitResp.isSuccessful) {
            throw AdapterException(
                submitResp.code,
                redactSensitiveText(support.extractErrorMessage(submitResp)),
                redactSensitiveText(submitResp.body),
                retryAfterMs = submitResp.retryAfterMs
            )
        }
        val submitJson = submitResp.parsedJson
            ?: throw AdapterException(
                submitResp.code,
                "fal.ai LatentSync 返回空响应或非合法 JSON: ${redactSensitiveText(submitResp.body).take(200)}",
                redactSensitiveText(submitResp.body)
            )

        val immediateVideoUrl = JsonPathExtractor.firstNonBlank(
            submitJson,
            "video.url",
            "data.video.url",
            "output.video.url"
        )
        if (immediateVideoUrl.isNotBlank()) {
            return downloadVideo(immediateVideoUrl, shotId, root)
        }

        val requestId = JsonPathExtractor.firstNonBlank(
            submitResp.parsedJson,
            "request_id",
            "id"
        )
        val rawStatusUrl = JsonPathExtractor.extractString(submitResp.parsedJson, "status_url")
            .ifBlank {
                if (requestId.isNotBlank()) {
                    "$root/fal-ai/latentsync/requests/$requestId/status"
                } else {
                    ""
                }
            }
        // status_url 来自服务端响应：必须与配置的 baseUrl 同主机，否则认证头会被发往第三方。
        val statusUrl = rawStatusUrl
            .takeIf { it.isNotBlank() }
            ?.let { requireSameHostUrl(it, root, "fal.ai LatentSync status_url") }
            .orEmpty()
        if (statusUrl.isBlank()) {
            throw AdapterException(
                submitResp.code,
                "fal.ai LatentSync 返回缺少 video.url、status_url 及 request_id",
                submitResp.body
            )
        }
        val submitResponseUrl = JsonPathExtractor.extractString(submitResp.parsedJson, "response_url")

        val attempts = maxAttempts.coerceIn(1, MAX_POLL_ATTEMPTS)
        val effectivePollIntervalMs = pollIntervalMs.coerceIn(0L, MAX_POLL_INTERVAL_MS)
        for (attempt in 0 until attempts) {
            currentCoroutineContext().ensureActive()
            val pollResp = getWithRateLimitRetry(statusUrl, effectivePollIntervalMs, "fal.ai LatentSync") { headers }
            if (!pollResp.isSuccessful) {
                throw AdapterException(
                    pollResp.code,
                    redactSensitiveText(support.extractErrorMessage(pollResp)),
                    redactSensitiveText(pollResp.body),
                    retryAfterMs = pollResp.retryAfterMs
                )
            }
            val pollJson = pollResp.parsedJson
                ?: throw AdapterException(
                    pollResp.code,
                    "fal.ai LatentSync 状态查询返回空响应或非合法 JSON: ${redactSensitiveText(pollResp.body).take(200)}",
                    redactSensitiveText(pollResp.body)
                )
            val status = JsonPathExtractor.firstNonBlank(
                pollJson,
                "status",
                "data.status"
            ).trim().uppercase()
            if (status.isBlank()) {
                throw AdapterException(pollResp.code, "fal.ai LatentSync 状态查询返回缺少 status", redactSensitiveText(pollResp.body))
            }

            when (status) {
                "COMPLETED", "SUCCEEDED", "SUCCESS" -> {
                    val inlineVideoUrl = JsonPathExtractor.firstNonBlank(
                        pollResp.parsedJson,
                        "video.url",
                        "data.video.url",
                        "output.video.url"
                    )
                    if (inlineVideoUrl.isNotBlank()) {
                        return downloadVideo(inlineVideoUrl, shotId, root)
                    }
                    val rawResponseUrl = JsonPathExtractor.extractString(pollResp.parsedJson, "response_url")
                        .ifBlank { submitResponseUrl }
                        .ifBlank {
                            if (requestId.isNotBlank()) {
                                "$root/fal-ai/latentsync/requests/$requestId"
                            } else {
                                ""
                            }
                        }
                    // response_url 同样来自响应体：跨主机时拒绝携带认证头访问。
                    val responseUrl = rawResponseUrl
                        .takeIf { it.isNotBlank() }
                        ?.let { requireSameHostUrl(it, root, "fal.ai LatentSync response_url") }
                        .orEmpty()
                    if (responseUrl.isBlank()) {
                        throw AdapterException(
                            pollResp.code,
                            "fal.ai LatentSync 任务完成但缺少 video.url 与 response_url",
                            redactSensitiveText(pollResp.body)
                        )
                    }
                    val resultResp = getWithRateLimitRetry(responseUrl, effectivePollIntervalMs, "fal.ai LatentSync") { headers }
                    if (!resultResp.isSuccessful) {
                        throw AdapterException(
                            resultResp.code,
                            redactSensitiveText(support.extractErrorMessage(resultResp)),
                            redactSensitiveText(resultResp.body),
                            retryAfterMs = resultResp.retryAfterMs
                        )
                    }
                    val resultJson = resultResp.parsedJson
                        ?: throw AdapterException(
                            resultResp.code,
                            "fal.ai LatentSync 结果查询返回空响应或非合法 JSON: ${redactSensitiveText(resultResp.body).take(200)}",
                            redactSensitiveText(resultResp.body)
                        )
                    val resultVideoUrl = JsonPathExtractor.firstNonBlank(
                        resultJson,
                        "video.url",
                        "data.video.url",
                        "output.video.url"
                    )
                    if (resultVideoUrl.isBlank()) {
                        throw AdapterException(resultResp.code, "fal.ai LatentSync 结果响应缺少 video.url", redactSensitiveText(resultResp.body))
                    }
                    return downloadVideo(resultVideoUrl, shotId, root)
                }

                "FAILED", "ERROR", "CANCELED", "CANCELLED" -> {
                    val errMsg = redactSensitiveText(
                        JsonPathExtractor.firstNonBlank(
                            pollResp.parsedJson,
                            "error.message",
                            "error",
                            "message",
                            "detail"
                        ).ifBlank { "fal.ai LatentSync 任务失败 (status=$status)" }
                    )
                    throw AdapterException(pollResp.code, errMsg, redactSensitiveText(pollResp.body))
                }

                "IN_QUEUE", "IN_PROGRESS", "QUEUED", "PROCESSING", "PENDING", "RUNNING" -> {
                    if (attempt < attempts - 1 && effectivePollIntervalMs > 0L) {
                        delay(effectivePollIntervalMs)
                    }
                }

                else -> {
                    if (attempt < attempts - 1 && effectivePollIntervalMs > 0L) {
                        delay(effectivePollIntervalMs)
                    }
                }
            }
        }
        val idLabel = requestId.ifBlank { statusUrl }
        throw AdapterException(408, "fal.ai LatentSync 任务轮询超时: $idLabel")
    }

    private suspend fun applyKlingLipSync(
        config: LipSyncModelConfig,
        videoUrl: String,
        audioUrl: String,
        shotId: String,
        pollIntervalMs: Long,
        maxAttempts: Int
    ): File {
        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { LipSyncProviderType.KLING_LIPSYNC.defaultBaseUrl },
            "/v1"
        )
        val endpoint = "$root/v1/videos/lip-sync"

        val submitBody = buildJsonObject {
            putJsonObject("input") {
                put("video_url", videoUrl)
                put("audio_url", audioUrl)
                put("mode", "audio2video")
            }
        }.toString()

        val submitResp = postJsonSafe(endpoint, submitBody, klingAuthHeaders(config), "可灵对口型")
        if (!submitResp.isSuccessful) {
            throw AdapterException(
                submitResp.code,
                redactSensitiveText(support.extractErrorMessage(submitResp)),
                redactSensitiveText(submitResp.body),
                retryAfterMs = submitResp.retryAfterMs
            )
        }
        val submitJson = submitResp.parsedJson
            ?: throw AdapterException(
                submitResp.code,
                "可灵对口型返回空响应或非合法 JSON: ${redactSensitiveText(submitResp.body).take(200)}",
                redactSensitiveText(submitResp.body)
            )
        val code = JsonPathExtractor.extractString(submitJson, "code").toIntOrNull() ?: 0
        if (code != 0) {
            val msg = JsonPathExtractor.extractString(submitResp.parsedJson, "message")
                .ifBlank { "可灵对口型错误码 $code" }
            throw AdapterException(submitResp.code, msg, submitResp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(submitResp.parsedJson, "data.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(submitResp.code, "可灵对口型返回缺少 data.task_id", submitResp.body)
        }

        val pollUrl = "$endpoint/$taskId"
        val attempts = maxAttempts.coerceIn(1, MAX_POLL_ATTEMPTS)
        val effectivePollIntervalMs = pollIntervalMs.coerceIn(0L, MAX_POLL_INTERVAL_MS)
        for (attempt in 0 until attempts) {
            currentCoroutineContext().ensureActive()
            val pollResp = getWithRateLimitRetry(pollUrl, effectivePollIntervalMs, "可灵对口型") {
                klingAuthHeaders(config)
            }
            if (!pollResp.isSuccessful) {
                throw AdapterException(
                    pollResp.code,
                    redactSensitiveText(support.extractErrorMessage(pollResp)),
                    redactSensitiveText(pollResp.body),
                    retryAfterMs = pollResp.retryAfterMs
                )
            }
            val pollJson = pollResp.parsedJson
                ?: throw AdapterException(
                    pollResp.code,
                    "可灵对口型状态查询返回空响应或非合法 JSON: ${redactSensitiveText(pollResp.body).take(200)}",
                    redactSensitiveText(pollResp.body)
                )
            val pollCode = JsonPathExtractor.extractString(pollJson, "code").toIntOrNull() ?: 0
            if (pollCode != 0) {
                val errMsg = JsonPathExtractor.extractString(pollResp.parsedJson, "message")
                    .ifBlank { "可灵对口型轮询错误码 $pollCode" }
                throw AdapterException(pollResp.code, errMsg, pollResp.body)
            }
            val status = JsonPathExtractor.firstNonBlank(
                pollResp.parsedJson,
                "data.task_status",
                "task_status"
            ).trim().lowercase()
            if (status.isBlank()) {
                throw AdapterException(pollResp.code, "可灵对口型状态查询返回缺少 data.task_status", pollResp.body)
            }

            when (status) {
                "succeed", "succeeded", "completed" -> {
                    val resultUrl = JsonPathExtractor.firstNonBlank(
                        pollResp.parsedJson,
                        "data.task_result.videos[0].url",
                        "task_result.videos[0].url"
                    )
                    if (resultUrl.isBlank()) {
                        throw AdapterException(pollResp.code, "可灵对口型成功但缺少输出视频 URL", pollResp.body)
                    }
                    return downloadVideo(resultUrl, shotId, root)
                }

                "failed", "error", "canceled", "cancelled" -> {
                    val errMsg = JsonPathExtractor.firstNonBlank(
                        pollResp.parsedJson,
                        "data.task_status_msg",
                        "message"
                    ).ifBlank { "可灵对口型任务失败" }
                    throw AdapterException(pollResp.code, errMsg, pollResp.body)
                }

                else -> {
                    if (attempt < attempts - 1 && effectivePollIntervalMs > 0L) {
                        delay(effectivePollIntervalMs)
                    }
                }
            }
        }
        throw AdapterException(408, "可灵对口型任务轮询超时: $taskId")
    }

    private suspend fun applyMuseTalkCompat(
        config: LipSyncModelConfig,
        videoUrl: String,
        audioUrl: String,
        shotId: String,
        pollIntervalMs: Long,
        maxAttempts: Int
    ): File {
        val root = support.stripPathSuffix(
            config.baseUrl.ifBlank { LipSyncProviderType.MUSETALK_COMPAT.defaultBaseUrl },
            "/v1"
        )
        val endpoint = "$root/v1/lip-sync"
        val headers = if (config.apiKey.isNotBlank()) {
            mapOf("Authorization" to "Bearer ${config.apiKey.trim()}")
        } else {
            emptyMap()
        }

        val submitBody = buildJsonObject {
            put("video_url", videoUrl)
            put("audio_url", audioUrl)
        }.toString()

        val submitResp = postJsonSafe(endpoint, submitBody, headers, "MuseTalk")
        if (!submitResp.isSuccessful) {
            throw AdapterException(
                submitResp.code,
                redactSensitiveText(support.extractErrorMessage(submitResp)),
                redactSensitiveText(submitResp.body),
                retryAfterMs = submitResp.retryAfterMs
            )
        }
        val submitJson = submitResp.parsedJson
            ?: throw AdapterException(
                submitResp.code,
                "MuseTalk 接口返回空响应或非合法 JSON: ${redactSensitiveText(submitResp.body).take(200)}",
                redactSensitiveText(submitResp.body)
            )

        val immediateUrl = JsonPathExtractor.firstNonBlank(
            submitJson,
            "video_url",
            "data.video_url",
            "output.video_url"
        )
        if (immediateUrl.isNotBlank()) {
            return downloadVideo(immediateUrl, shotId, root)
        }

        val taskId = JsonPathExtractor.firstNonBlank(
            submitResp.parsedJson,
            "task_id",
            "data.task_id",
            "id"
        )
        if (taskId.isBlank()) {
            throw AdapterException(submitResp.code, "MuseTalk 接口未返回 video_url 或 task_id", submitResp.body)
        }

        val pollUrl = "$endpoint/$taskId"
        val attempts = maxAttempts.coerceIn(1, MAX_POLL_ATTEMPTS)
        val effectivePollIntervalMs = pollIntervalMs.coerceIn(0L, MAX_POLL_INTERVAL_MS)
        for (attempt in 0 until attempts) {
            currentCoroutineContext().ensureActive()
            val pollResp = getWithRateLimitRetry(pollUrl, effectivePollIntervalMs, "MuseTalk") { headers }
            if (!pollResp.isSuccessful) {
                throw AdapterException(
                    pollResp.code,
                    redactSensitiveText(support.extractErrorMessage(pollResp)),
                    redactSensitiveText(pollResp.body),
                    retryAfterMs = pollResp.retryAfterMs
                )
            }
            val pollJson = pollResp.parsedJson
                ?: throw AdapterException(
                    pollResp.code,
                    "MuseTalk 状态查询返回空响应或非合法 JSON: ${redactSensitiveText(pollResp.body).take(200)}",
                    redactSensitiveText(pollResp.body)
                )
            val status = JsonPathExtractor.firstNonBlank(
                pollJson,
                "status",
                "data.status",
                "task_status",
                "data.task_status"
            ).trim().lowercase()
            val resultUrl = JsonPathExtractor.firstNonBlank(
                pollResp.parsedJson,
                "video_url",
                "data.video_url",
                "output.video_url"
            )
            if (status.isBlank() && resultUrl.isBlank()) {
                throw AdapterException(pollResp.code, "MuseTalk 状态查询返回缺少 status 和 video_url", pollResp.body)
            }

            when {
                status in setOf("failed", "error", "canceled", "cancelled") -> {
                    val errMsg = JsonPathExtractor.firstNonBlank(
                        pollResp.parsedJson,
                        "error.message",
                        "message",
                        "detail"
                    ).ifBlank { "MuseTalk 对口型任务失败" }
                    throw AdapterException(pollResp.code, errMsg, pollResp.body)
                }

                status in setOf("succeed", "succeeded", "completed", "done", "success") ||
                    (status.isBlank() && resultUrl.isNotBlank()) -> {
                    if (resultUrl.isBlank()) {
                        throw AdapterException(pollResp.code, "MuseTalk 任务完成但缺少 video_url", pollResp.body)
                    }
                    return downloadVideo(resultUrl, shotId, root)
                }

                else -> {
                    if (attempt < attempts - 1 && effectivePollIntervalMs > 0L) {
                        delay(effectivePollIntervalMs)
                    }
                }
            }
        }
        throw AdapterException(408, "MuseTalk 对口型任务轮询超时: $taskId")
    }

    private fun klingAuthHeaders(config: LipSyncModelConfig): Map<String, String> {
        val rawKey = config.apiKey.trim()
        val secret = config.secondaryKey.trim()
        val token = when {
            secret.isNotBlank() -> KlingVideoAdapter.signJwtHs256(rawKey, secret, nowSeconds())
            rawKey.contains("|") -> {
                val parts = rawKey.split("|", limit = 2)
                if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    KlingVideoAdapter.signJwtHs256(parts[0].trim(), parts[1].trim(), nowSeconds())
                } else {
                    rawKey
                }
            }
            else -> rawKey
        }
        return mapOf("Authorization" to "Bearer $token")
    }

    private fun nextUniqueTimestampMs(): Long {
        while (true) {
            val prev = lastDownloadTimestampMs.get()
            val next = maxOf(System.currentTimeMillis(), prev + 1L)
            if (lastDownloadTimestampMs.compareAndSet(prev, next)) {
                return next
            }
        }
    }

    private suspend fun downloadVideo(videoUrl: String, shotId: String, providerBase: String): File = withContext(Dispatchers.IO) {
        val parsedUrl = requireRemoteVideoUrl(videoUrl)
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        val safeShotId = shotId.trim().replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "shot" }
        val timestamp = nextUniqueTimestampMs()
        val targetFile = File(outputDir, "lipsync_${safeShotId}_${timestamp}.mp4")
        val request = Request.Builder().url(parsedUrl).get().build()
        val tmpFile = File.createTempFile("lipsync_", ".tmp", outputDir)
        try {
            support.executeCancellable(request, support.httpClient.mediaDownloads(providerBase)) { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.boundedText().orEmpty()
                    throw AdapterException(
                        httpCode = response.code,
                        message = "对口型视频下载失败 HTTP ${response.code}",
                        rawBody = errBody
                    )
                }
                val body = response.body
                    ?: throw AdapterException(response.code, "对口型视频下载响应体为空")
                FileOutputStream(tmpFile).use { fos ->
                    body.copyBounded(fos, VIDEO_LIMIT)
                }
            }
            if (!tmpFile.exists() || tmpFile.length() == 0L) {
                throw AdapterException(200, "下载的对口型视频文件为空")
            }
            Files.move(tmpFile.toPath(), targetFile.toPath())
            targetFile
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }

    private suspend fun postJsonSafe(
        url: String,
        bodyJson: String,
        headers: Map<String, String>,
        providerLabel: String
    ): HttpCallResult {
        return try {
            support.postJson(url, bodyJson, headers, sameOriginOnly = true)
        } catch (e: IllegalArgumentException) {
            throw AdapterException(
                0,
                "$providerLabel 请求配置无效（或鉴权头非法）: ${redactSensitiveText(e.message ?: "IllegalArgumentException")}"
            )
        }
    }

    private suspend fun getWithRateLimitRetry(
        url: String,
        fallbackDelayMs: Long,
        providerLabel: String,
        headers: () -> Map<String, String>
    ): HttpCallResult {
        var rateLimitRetries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val resp = try {
                support.get(url, headers(), sameOriginOnly = true)
            } catch (e: IllegalArgumentException) {
                throw AdapterException(
                    0,
                    "$providerLabel 轮询请求配置无效（或鉴权头非法）: ${redactSensitiveText(e.message ?: "IllegalArgumentException")}"
                )
            }
            if (resp.code == 429 && rateLimitRetries < MAX_RATE_LIMIT_RETRIES) {
                rateLimitRetries++
                val backoffMs = resolveRateLimitDelayMs(
                    retryAfterMs = resp.retryAfterMs,
                    attempt = rateLimitRetries,
                    fallbackBaseMs = fallbackDelayMs
                )
                if (backoffMs > 0L) {
                    delay(backoffMs)
                }
                continue
            }
            return resp
        }
    }

    private fun resolveRateLimitDelayMs(
        retryAfterMs: Long?,
        attempt: Int,
        fallbackBaseMs: Long
    ): Long {
        if (retryAfterMs != null && retryAfterMs > 0L) {
            return retryAfterMs.coerceIn(
                HttpAdapterSupport.MIN_RETRY_AFTER_MS,
                HttpAdapterSupport.MAX_RETRY_AFTER_MS
            )
        }
        val base = fallbackBaseMs.coerceAtLeast(0L)
        if (base == 0L) return 0L
        val shift = (attempt - 1).coerceIn(0, 4)
        return (base * (1L shl shift)).coerceAtMost(HttpAdapterSupport.MAX_RETRY_AFTER_MS)
    }

    companion object {
        val SUPPORTED_AUDIO_EXTENSIONS: Set<String> = setOf(
            "mp3", "wav", "m4a", "aac", "ogg", "flac", "opus", "webm"
        )
        const val MAX_AUDIO_FILE_BYTES: Long = 50L * 1024L * 1024L
        const val MAX_POLL_ATTEMPTS: Int = 180
        const val MAX_POLL_INTERVAL_MS: Long = 60_000L
        const val MAX_RATE_LIMIT_RETRIES: Int = 3
    }
}
