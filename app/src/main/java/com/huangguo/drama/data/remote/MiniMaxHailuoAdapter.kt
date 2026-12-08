package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class MiniMaxHailuoAdapter(
    private val support: HttpAdapterSupport
) : VideoModelAdapter {

    override val providerType = VideoProviderType.HAILUO

    private fun rootUrl(baseUrl: String): String =
        support.normalizeBaseUrl(baseUrl).removeSuffix("/v1")

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${config.apiKey.trim()}"
    )

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val root = rootUrl(config.baseUrl)
        val endpoint = "$root/v1/video_generation"
        val resolution = if (config.defaultResolution.contains("1080", true)) "1080P" else "768P"

        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { providerType.defaultModel })
            put("prompt", request.prompt)
            if (request.firstFrameUrl.isNotBlank()) {
                put("first_frame_image", request.firstFrameUrl)
            }
            put("duration", if (request.durationSeconds >= 8) 10 else 6)
            put("resolution", resolution)
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }
        val statusCode = JsonPathExtractor.extractString(resp.parsedJson, "base_resp.status_code").toIntOrNull() ?: 0
        if (statusCode != 0) {
            val msg = JsonPathExtractor.extractString(resp.parsedJson, "base_resp.status_msg")
            throw AdapterException(resp.code, msg.ifBlank { "海螺错误码 $statusCode" }, resp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(resp.parsedJson, "task_id", "data.task_id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "海螺返回缺少 task_id", resp.body)
        }
        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = "$root/v1/query/video_generation?task_id=$taskId",
            rawResponse = resp.body
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val root = rootUrl(config.baseUrl)
        val url = submission.pollEndpointHint.ifBlank {
            "$root/v1/query/video_generation?task_id=${submission.taskId}"
        }
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }

        val status = JsonPathExtractor.extractString(resp.parsedJson, "status").lowercase()
        var videoUrl = JsonPathExtractor.firstNonBlank(resp.parsedJson, "video_url", "file.download_url")
        val fileId = JsonPathExtractor.extractString(resp.parsedJson, "file_id")

        return when (status) {
            "success", "completed", "succeeded" -> {
                if (videoUrl.isBlank() && fileId.isNotBlank()) {
                    val fileResp = support.get("$root/v1/files/retrieve?file_id=$fileId", authHeaders(config))
                    if (fileResp.isSuccessful) {
                        videoUrl = JsonPathExtractor.firstNonBlank(
                            fileResp.parsedJson,
                            "file.download_url",
                            "download_url"
                        )
                    }
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = videoUrl,
                    rawResponse = resp.body
                )
            }

            "fail", "failed", "error" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.firstNonBlank(
                    resp.parsedJson,
                    "base_resp.status_msg",
                    "error"
                ).ifBlank { "海螺视频生成失败" },
                rawResponse = resp.body
            )

            "preparing", "queueing", "pending" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PENDING,
                progressPercent = 20,
                rawResponse = resp.body
            )

            else -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PROCESSING,
                progressPercent = 55,
                rawResponse = resp.body
            )
        }
    }

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult {
        val url = "${rootUrl(config.baseUrl)}/v1/query/video_generation?task_id=probe_test_id"
        return support.probeEndpoint(url, authHeaders(config))
    }
}
