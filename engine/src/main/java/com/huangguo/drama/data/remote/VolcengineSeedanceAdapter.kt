package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class VolcengineSeedanceAdapter(
    private val support: HttpAdapterSupport
) : HttpVideoModelAdapter {

    override val providerType = VideoProviderType.SEEDANCE

    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        requestedSeconds.coerceIn(4, 10)

    private fun apiRoot(baseUrl: String): String {
        val clean = support.normalizeBaseUrl(baseUrl.ifBlank { providerType.defaultBaseUrl })
        return if (clean.endsWith("/api/v3", ignoreCase = true)) clean else "$clean/api/v3"
    }

    private fun isRemoteHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${config.apiKey.trim()}"
    )

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val endpoint = "${apiRoot(config.baseUrl)}/contents/generations/tasks"
        val firstFrame = request.firstFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val lastFrame = request.lastFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val hasFirstFrame = firstFrame.isNotBlank()
        val hasLastFrame = lastFrame.isNotBlank()
        val hasFirstAndLastFrame = hasFirstFrame && hasLastFrame
        // Seedance API forbids mixing first_frame with reference_image, and requires first_frame before last_frame.
        val extraReferenceUrls = if (hasFirstFrame) {
            emptyList()
        } else {
            request.referenceImageUrls
                .map { it.trim() }
                .filter { isRemoteHttpUrl(it) }
                .distinct()
                .take(MAX_REFERENCE_IMAGES)
        }
        val includeLastFrame = hasFirstAndLastFrame

        val contentArray = buildJsonArray {
            add(buildJsonObject {
                put("type", "text")
                put("text", request.prompt)
            })
            if (hasFirstFrame) {
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject {
                        put("url", firstFrame)
                    })
                    put("role", "first_frame")
                })
            }
            if (includeLastFrame) {
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject {
                        put("url", lastFrame)
                    })
                    put("role", "last_frame")
                })
            }
            extraReferenceUrls.forEach { refUrl ->
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject {
                        put("url", refUrl)
                    })
                    put("role", "reference_image")
                })
            }
        }
        val body = buildJsonObject {
            put("model", config.modelName.ifBlank { providerType.defaultModel })
            put("content", contentArray)
            put("ratio", request.aspectRatio.ifBlank { "16:9" })
            put("duration", resolveRequestedDurationSeconds(request.durationSeconds))
            put("resolution", request.resolution.ifBlank { config.defaultResolution.ifBlank { "720p" } })
            if (request.generateAudio) {
                put("generate_audio", true)
            }
            request.seed?.let { put("seed", it) }
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson as? JsonObject
            ?: throw AdapterException(resp.code, "Seedance 返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val taskId = JsonPathExtractor.firstNonBlank(parsed, "id", "data.id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "Seedance 返回缺少任务 id", resp.body)
        }
        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = "$endpoint/$taskId",
            rawResponse = resp.body
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val url = requireSameHostUrl(submission.pollEndpointHint.ifBlank {
            "${apiRoot(config.baseUrl)}/contents/generations/tasks/${submission.taskId}"
        }, config.baseUrl.ifBlank { providerType.defaultBaseUrl }, "视频轮询地址")
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson as? JsonObject
            ?: throw AdapterException(resp.code, "Seedance 状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val status = JsonPathExtractor.extractString(parsed, "status").trim().lowercase()
        if (status.isBlank()) {
            throw AdapterException(resp.code, "Seedance 状态查询返回缺少 status", resp.body)
        }
        val videoUrl = JsonPathExtractor.firstNonBlank(
            parsed,
            "content.video_url",
            "content[0].video_url",
            "video_url"
        ).trim()
        return when (status) {
            "succeeded", "completed", "success" -> {
                if (videoUrl.isBlank()) {
                    throw AdapterException(resp.code, "Seedance 渲染完成但未返回视频下载地址", resp.body)
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = requireRemoteVideoUrl(videoUrl),
                    rawResponse = resp.body
                )
            }

            "failed", "cancelled", "canceled", "expired", "error" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.firstNonBlank(
                    resp.parsedJson,
                    "error.message",
                    "error.code",
                    "message"
                ).ifBlank { "Seedance 生成失败" },
                rawResponse = resp.body
            )

            "queued", "pending" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PENDING,
                progressPercent = 15,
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
        val url = "${apiRoot(config.baseUrl)}/contents/generations/tasks/probe_test_id"
        return support.probeEndpoint(url, authHeaders(config))
    }

    companion object {
        private const val MAX_REFERENCE_IMAGES = 4
    }
}
