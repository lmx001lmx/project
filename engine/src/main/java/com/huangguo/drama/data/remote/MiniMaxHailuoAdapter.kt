package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.URLEncoder

class MiniMaxHailuoAdapter(
    private val support: HttpAdapterSupport
) : HttpVideoModelAdapter {

    override val providerType = VideoProviderType.HAILUO

    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        if (requestedSeconds > 6) 10 else 6

    private fun rootUrl(baseUrl: String): String =
        support.stripPathSuffix(baseUrl.ifBlank { providerType.defaultBaseUrl }, "/v1")

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${config.apiKey.trim()}"
    )

    private fun isRemoteHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun encodeQueryParam(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val root = rootUrl(config.baseUrl)
        val endpoint = "$root/v1/video_generation"
        val resolvedResolution = request.resolution.ifBlank { config.defaultResolution }
        val duration = resolveRequestedDurationSeconds(request.durationSeconds)
        val resolution = if (resolvedResolution.contains("1080", true) && duration < 10) "1080P" else "768P"

        val validRefUrls = request.referenceImageUrls
            .map { it.trim() }
            .filter { isRemoteHttpUrl(it) }
            .distinct()
        val explicitFirstFrame = request.firstFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val resolvedAspectRatio = request.aspectRatio.ifBlank { "16:9" }
        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { providerType.defaultModel })
            put("prompt", request.prompt)
            if (explicitFirstFrame.isNotBlank()) {
                put("first_frame_image", explicitFirstFrame)
            } else if (validRefUrls.isNotEmpty()) {
                put("subject_reference", buildJsonArray {
                    validRefUrls.forEach { refUrl ->
                        add(buildJsonObject {
                            put("type", "character")
                            put("image", buildJsonArray { add(refUrl) })
                        })
                    }
                })
            }
            put("duration", duration)
            put("resolution", resolution)
            put("aspect_ratio", resolvedAspectRatio)
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "海螺返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val statusCode = JsonPathExtractor.extractString(parsed, "base_resp.status_code").toIntOrNull() ?: 0
        if (statusCode != 0) {
            val msg = JsonPathExtractor.extractString(parsed, "base_resp.status_msg")
            throw AdapterException(resp.code, msg.ifBlank { "海螺错误码 $statusCode" }, resp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(parsed, "task_id", "data.task_id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "海螺返回缺少 task_id", resp.body)
        }
        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = "$root/v1/query/video_generation?task_id=${encodeQueryParam(taskId)}",
            rawResponse = resp.body
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val root = rootUrl(config.baseUrl)
        val url = requireSameHostUrl(submission.pollEndpointHint.ifBlank {
            "$root/v1/query/video_generation?task_id=${encodeQueryParam(submission.taskId)}"
        }, config.baseUrl.ifBlank { providerType.defaultBaseUrl }, "视频轮询地址")
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "海螺状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val statusCode = JsonPathExtractor.extractString(parsed, "base_resp.status_code").toIntOrNull() ?: 0
        if (statusCode != 0) {
            val msg = JsonPathExtractor.extractString(parsed, "base_resp.status_msg")
            throw AdapterException(resp.code, msg.ifBlank { "海螺错误码 $statusCode" }, resp.body)
        }

        val status = JsonPathExtractor.extractString(parsed, "status").trim().lowercase()
        if (status.isBlank()) {
            throw AdapterException(resp.code, "海螺状态查询返回缺少 status", resp.body)
        }
        var videoUrl = JsonPathExtractor.firstNonBlank(parsed, "video_url", "file.download_url").trim()
        val fileId = JsonPathExtractor.extractString(parsed, "file_id").trim()

        return when (status) {
            "success", "completed", "succeeded" -> {
                if (videoUrl.isBlank() && fileId.isNotBlank()) {
                    val fileResp = support.get(
                        "$root/v1/files/retrieve?file_id=${encodeQueryParam(fileId)}",
                        authHeaders(config)
                    )
                    if (!fileResp.isSuccessful) {
                        throw AdapterException(fileResp.code, support.extractErrorMessage(fileResp), fileResp.body,
                            retryAfterMs = fileResp.retryAfterMs, resultFileLookup = true)
                    }
                    val fileParsed = fileResp.parsedJson
                        ?: throw AdapterException(
                            fileResp.code,
                            "海螺文件查询返回空响应或非合法 JSON: ${fileResp.body.take(200)}",
                            fileResp.body
                        )
                    val fileStatusCode = JsonPathExtractor.extractString(
                        fileParsed,
                        "base_resp.status_code"
                    ).toIntOrNull() ?: 0
                    if (fileStatusCode != 0) {
                        val fileErr = JsonPathExtractor.extractString(fileParsed, "base_resp.status_msg")
                        throw AdapterException(
                            fileResp.code,
                            fileErr.ifBlank { "海螺文件查询错误码 $fileStatusCode" },
                            fileResp.body
                        )
                    }
                    videoUrl = JsonPathExtractor.firstNonBlank(
                        fileParsed,
                        "file.download_url",
                        "download_url"
                    ).trim()
                }
                if (videoUrl.isBlank()) {
                    throw AdapterException(resp.code, "海螺渲染完成但未返回视频下载地址", resp.body)
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = requireRemoteVideoUrl(videoUrl),
                    rawResponse = resp.body
                )
            }

            "fail", "failed", "error", "canceled", "cancelled" -> VideoTaskStatusResult(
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
