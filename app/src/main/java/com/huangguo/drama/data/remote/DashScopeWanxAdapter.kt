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

class DashScopeWanxAdapter(
    private val support: HttpAdapterSupport
) : HttpVideoModelAdapter {

    override val providerType = VideoProviderType.WANX

    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        if (requestedSeconds > 5) 10 else 5

    private fun rootUrl(baseUrl: String): String =
        support.stripPathSuffix(baseUrl.ifBlank { providerType.defaultBaseUrl }, "/api/v1")

    private fun authHeaders(config: VideoModelConfig, asyncSubmit: Boolean = false): Map<String, String> =
        buildMap {
            put("Authorization", "Bearer ${config.apiKey.trim()}")
            if (asyncSubmit) {
                put("X-DashScope-Async", "enable")
            }
        }

    private fun isRemoteHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    internal fun resolveSize(resolution: String, aspectRatio: String): String {
        val res = resolution.trim().lowercase()
        val ratio = aspectRatio.trim()
        return when {
            res.contains("1080") -> when (ratio) {
                "16:9" -> "1920*1080"
                "9:16" -> "1080*1920"
                "1:1" -> "1440*1440"
                "4:3" -> "1632*1248"
                "3:4" -> "1248*1632"
                else -> "1920*1080"
            }

            res.contains("480") -> when (ratio) {
                "16:9" -> "832*480"
                "9:16" -> "480*832"
                "1:1" -> "624*624"
                "4:3" -> "720*544"
                "3:4" -> "544*720"
                else -> "832*480"
            }

            else -> when (ratio) {
                "16:9" -> "1280*720"
                "9:16" -> "720*1280"
                "1:1" -> "960*960"
                "4:3" -> "1088*832"
                "3:4" -> "832*1088"
                else -> "1280*720"
            }
        }
    }

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val root = rootUrl(config.baseUrl)
        val endpoint = "$root/api/v1/services/aigc/video-generation/video-synthesis"
        val resolvedResolution = request.resolution.ifBlank { config.defaultResolution }
        val size = resolveSize(resolvedResolution, request.aspectRatio)

        val validRefUrls = request.referenceImageUrls
            .map { it.trim() }
            .filter { isRemoteHttpUrl(it) }
            .distinct()
        val effectiveImgUrl = request.firstFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty().ifBlank {
            validRefUrls.firstOrNull().orEmpty()
        }
        val hasFirstFrame = effectiveImgUrl.isNotBlank()
        val configuredModel = config.modelName.ifBlank { providerType.defaultModel }
        // Automatically switch t2v model variant to i2v when a first-frame or reference image is provided
        val resolvedModel = if (hasFirstFrame && configuredModel.contains("-t2v-", ignoreCase = true)) {
            configuredModel.replace("-t2v-", "-i2v-", ignoreCase = true)
        } else {
            configuredModel
        }

        val inputObj = buildJsonObject {
            put("prompt", request.prompt)
            if (request.negativePrompt.isNotBlank()) {
                put("negative_prompt", request.negativePrompt)
            }
            if (hasFirstFrame) {
                put("img_url", effectiveImgUrl)
            }
            if (validRefUrls.isNotEmpty()) {
                put("reference_image_urls", buildJsonArray {
                    validRefUrls.forEach { add(it) }
                })
            }
        }
        val paramsObj = buildJsonObject {
            put("size", size)
            put("duration", resolveRequestedDurationSeconds(request.durationSeconds))
            put("prompt_extend", true)
            request.seed?.let { put("seed", it) }
        }
        val body = buildJsonObject {
            put("model", resolvedModel)
            put("input", inputObj)
            put("parameters", paramsObj)
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config, asyncSubmit = true))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "通义万相返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val taskId = JsonPathExtractor.firstNonBlank(parsed, "output.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "通义万相返回缺少 output.task_id", resp.body)
        }
        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = "$root/api/v1/tasks/$taskId",
            rawResponse = resp.body
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val url = requireSameHostUrl(submission.pollEndpointHint.ifBlank {
            "${rootUrl(config.baseUrl)}/api/v1/tasks/${submission.taskId}"
        }, config.baseUrl.ifBlank { providerType.defaultBaseUrl }, "视频轮询地址")
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "通义万相状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val status = JsonPathExtractor.firstNonBlank(
            parsed,
            "output.task_status",
            "task_status"
        ).trim().uppercase()
        if (status.isBlank()) {
            throw AdapterException(resp.code, "通义万相状态查询返回缺少 output.task_status", resp.body)
        }
        val videoUrl = JsonPathExtractor.firstNonBlank(
            parsed,
            "output.video_url",
            "output.results[0].url"
        ).trim()
        return when (status) {
            "SUCCEEDED" -> {
                if (videoUrl.isBlank()) {
                    throw AdapterException(resp.code, "通义万相渲染完成但未返回视频下载地址", resp.body)
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = requireRemoteVideoUrl(videoUrl),
                    rawResponse = resp.body
                )
            }

            "FAILED", "CANCELED", "CANCELLED", "UNKNOWN" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.firstNonBlank(
                    resp.parsedJson,
                    "output.message",
                    "message"
                ).ifBlank { "通义万相生成失败" },
                rawResponse = resp.body
            )

            "PENDING" -> VideoTaskStatusResult(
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
        val url = "${rootUrl(config.baseUrl)}/api/v1/tasks/probe_test_id"
        return support.probeEndpoint(url, authHeaders(config))
    }
}
