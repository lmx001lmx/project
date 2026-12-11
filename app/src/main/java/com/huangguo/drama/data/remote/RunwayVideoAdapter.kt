package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class RunwayVideoAdapter(
    private val support: HttpAdapterSupport
) : VideoModelAdapter {

    override val providerType = VideoProviderType.RUNWAY

    private fun rootUrl(baseUrl: String): String =
        support.stripPathSuffix(baseUrl.ifBlank { providerType.defaultBaseUrl }, "/v1")

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${config.apiKey.trim()}",
        "X-Runway-Version" to "2024-11-06"
    )

    internal fun resolveRatio(resolution: String, aspectRatio: String): String {
        val is1080p = resolution.contains("1080", ignoreCase = true)
        return if (is1080p) {
            when (aspectRatio.trim()) {
                "16:9" -> "1920:1080"
                "9:16" -> "1080:1920"
                "1:1" -> "1080:1080"
                "4:3" -> "1440:1080"
                "3:4" -> "1080:1440"
                else -> "1080:1920"
            }
        } else {
            when (aspectRatio.trim()) {
                "16:9" -> "1280:720"
                "9:16" -> "720:1280"
                "1:1" -> "960:960"
                "4:3" -> "1104:832"
                "3:4" -> "832:1104"
                else -> "720:1280"
            }
        }
    }

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val root = rootUrl(config.baseUrl)
        val validRefUrls = request.referenceImageUrls
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        val effectivePromptImage = request.firstFrameUrl.trim().ifBlank {
            validRefUrls.firstOrNull().orEmpty()
        }
        val extraRefUrls = validRefUrls.filter { it != effectivePromptImage }
        val hasImage = effectivePromptImage.isNotBlank()
        val endpoint = "$root/v1/${if (hasImage) "image_to_video" else "text_to_video"}"
        val resolvedResolution = request.resolution.ifBlank { config.defaultResolution }
        val ratio = resolveRatio(resolvedResolution, request.aspectRatio)

        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { providerType.defaultModel })
            put("promptText", request.prompt)
            if (hasImage) {
                put("promptImage", effectivePromptImage)
            }
            if (extraRefUrls.isNotEmpty()) {
                put("referenceImages", buildJsonArray {
                    extraRefUrls.take(MAX_REFERENCE_IMAGES).forEach { refUrl ->
                        add(buildJsonObject {
                            put("uri", refUrl)
                        })
                    }
                })
            }
            put("ratio", ratio)
            put("duration", if (request.durationSeconds > 5) 10 else 5)
            request.seed?.let { put("seed", it) }
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "Runway 返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val taskId = JsonPathExtractor.firstNonBlank(parsed, "id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "Runway 返回缺少任务 id", resp.body)
        }
        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = "$root/v1/tasks/$taskId",
            rawResponse = resp.body
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val url = submission.pollEndpointHint.ifBlank {
            "${rootUrl(config.baseUrl)}/v1/tasks/${submission.taskId}"
        }
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "Runway 状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val status = JsonPathExtractor.extractString(parsed, "status").trim().uppercase()
        if (status.isBlank()) {
            throw AdapterException(resp.code, "Runway 状态查询返回缺少 status", resp.body)
        }
        val videoUrl = JsonPathExtractor.firstNonBlank(parsed, "output[0]", "output.url").trim()
        return when (status) {
            "SUCCEEDED" -> {
                if (videoUrl.isBlank()) {
                    throw AdapterException(resp.code, "Runway 渲染完成但未返回视频下载地址", resp.body)
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = videoUrl,
                    rawResponse = resp.body
                )
            }

            "FAILED", "CANCELLED", "CANCELED" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.firstNonBlank(
                    resp.parsedJson,
                    "failure",
                    "failureCode",
                    "error"
                ).ifBlank { "Runway 生成失败" },
                rawResponse = resp.body
            )

            "PENDING", "THROTTLED" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PENDING,
                progressPercent = 15,
                rawResponse = resp.body
            )

            else -> {
                val rawProgress = JsonPathExtractor.extractString(resp.parsedJson, "progress").toFloatOrNull()
                val pct = (rawProgress?.let { if (it <= 1f) (it * 100f).toInt() else it.toInt() } ?: 55)
                    .coerceIn(10, 95)
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.PROCESSING,
                    progressPercent = pct,
                    rawResponse = resp.body
                )
            }
        }
    }

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult {
        val url = "${rootUrl(config.baseUrl)}/v1/tasks/probe_test_id"
        return support.probeEndpoint(url, authHeaders(config))
    }

    companion object {
        private const val MAX_REFERENCE_IMAGES = 3
    }
}
