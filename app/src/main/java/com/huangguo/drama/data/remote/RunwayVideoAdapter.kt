package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class RunwayVideoAdapter(
    private val support: HttpAdapterSupport
) : VideoModelAdapter {

    override val providerType = VideoProviderType.RUNWAY

    private fun rootUrl(baseUrl: String): String =
        support.normalizeBaseUrl(baseUrl).removeSuffix("/v1")

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${config.apiKey.trim()}",
        "X-Runway-Version" to "2024-11-06"
    )

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val root = rootUrl(config.baseUrl)
        val hasImage = request.firstFrameUrl.isNotBlank()
        val endpoint = "$root/v1/${if (hasImage) "image_to_video" else "text_to_video"}"
        val ratio = when (request.aspectRatio) {
            "16:9" -> "1280:720"
            "1:1" -> "960:960"
            else -> "720:1280"
        }

        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { providerType.defaultModel })
            put("promptText", request.prompt)
            if (hasImage) {
                put("promptImage", request.firstFrameUrl)
            }
            put("ratio", ratio)
            put("duration", if (request.durationSeconds >= 8) 10 else 5)
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(resp.parsedJson, "id", "task_id")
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
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }
        val status = JsonPathExtractor.extractString(resp.parsedJson, "status").uppercase()
        val videoUrl = JsonPathExtractor.firstNonBlank(resp.parsedJson, "output[0]", "output.url")
        return when (status) {
            "SUCCEEDED" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = videoUrl,
                rawResponse = resp.body
            )

            "FAILED", "CANCELLED" -> VideoTaskStatusResult(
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
                val pct = (JsonPathExtractor.extractString(resp.parsedJson, "progress").toFloatOrNull()
                    ?.times(100f)?.toInt() ?: 55).coerceIn(10, 95)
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
}
