package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull

class CustomRestVideoAdapter(
    private val support: HttpAdapterSupport
) : HttpVideoModelAdapter {

    override val providerType = VideoProviderType.CUSTOM_REST

    // 自定义模板按请求原样透传时长，预算与账本必须使用同一原始值（不做档位归一化）。
    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        requestedSeconds.coerceAtLeast(1)

    private fun buildHeaders(config: VideoModelConfig): Map<String, String> {
        val tpl = config.customTemplate
        val headers = linkedMapOf<String, String>()
        if (config.apiKey.isNotBlank() && tpl.authHeaderName.isNotBlank()) {
            headers[tpl.authHeaderName.trim()] = "${tpl.authValuePrefix}${config.apiKey.trim()}"
        }
        val extra = JsonPathExtractor.parseOrNull(tpl.extraHeadersJson) as? JsonObject
        extra?.forEach { (k, v) ->
            val key = k.trim()
            val value = (v as? JsonPrimitive)?.contentOrNull?.trim()
            if (key.isNotEmpty() && !value.isNullOrEmpty()) {
                headers[key] = value
            }
        }
        return headers
    }

    private fun joinUrl(baseUrl: String, path: String): String {
        val trimmedPath = path.trim()
        if (trimmedPath.startsWith("http://", ignoreCase = true) ||
            trimmedPath.startsWith("https://", ignoreCase = true)
        ) {
            return requireSameHostUrl(
                trimmedPath,
                baseUrl.ifBlank { providerType.defaultBaseUrl },
                "自定义接口地址"
            )
        }
        val cleanBase = support.normalizeBaseUrl(baseUrl.ifBlank { providerType.defaultBaseUrl })
        val cleanPath = "/" + trimmedPath.trimStart('/')
        return "$cleanBase$cleanPath"
    }

    internal fun cleanRenderedBody(
        rendered: String,
        referenceImageUrls: List<String> = emptyList()
    ): String {
        val parsed = JsonPathExtractor.parseOrNull(rendered) ?: return rendered
        val pruned = pruneEmptyFrameUrlFields(parsed)
        val enriched = if (pruned is JsonObject &&
            referenceImageUrls.isNotEmpty() &&
            !pruned.containsKey("reference_image_urls")
        ) {
            JsonObject(
                pruned + ("reference_image_urls" to buildJsonArray {
                    referenceImageUrls.forEach { add(it) }
                })
            )
        } else {
            pruned
        }
        return enriched.toString()
    }

    private fun pruneEmptyFrameUrlFields(element: JsonElement): JsonElement = when (element) {
        is JsonObject -> JsonObject(
            element.mapNotNull { (key, value) ->
                val isEmptyFrameUrl = (key == "image_url" || key == "last_frame_url") &&
                    value is JsonPrimitive &&
                    value.isString &&
                    value.content.isBlank()
                if (isEmptyFrameUrl) null else key to pruneEmptyFrameUrlFields(value)
            }.toMap()
        )

        is JsonArray -> JsonArray(element.map { pruneEmptyFrameUrlFields(it) })
        else -> element
    }

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val tpl = config.customTemplate
        val url = joinUrl(config.baseUrl, tpl.submitPath)
        val resolvedResolution = request.resolution.ifBlank { config.defaultResolution }
        val validRefUrls = request.referenceImageUrls
            .map { it.trim() }
            .filter { isRemoteHttpUrl(it) }
            .distinct()
        val safeFirstFrame = request.firstFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val safeLastFrame = request.lastFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val effectiveFirstFrame = safeFirstFrame.ifBlank {
            validRefUrls.firstOrNull().orEmpty()
        }
        val refUrlsJson = buildJsonArray {
            validRefUrls.forEach { add(it) }
        }.toString()
        val renderedBody = JsonPathExtractor.renderTemplate(
            tpl.requestBodyTemplate,
            mapOf(
                "model" to config.modelName.ifBlank { providerType.defaultModel },
                "prompt" to request.prompt,
                "negative_prompt" to request.negativePrompt,
                "aspect_ratio" to request.aspectRatio,
                "duration" to resolveRequestedDurationSeconds(request.durationSeconds).toString(),
                "resolution" to resolvedResolution,
                "image_url" to effectiveFirstFrame,
                "last_frame_url" to safeLastFrame,
                "reference_image_urls" to refUrlsJson,
                "seed" to (request.seed?.toString() ?: "null"),
                "fps" to (request.fps?.toString() ?: "null"),
                "generate_audio" to request.generateAudio.toString(),
                "camera_movement" to request.cameraMovement
            ),
            rawJsonKeys = setOf("reference_image_urls")
        )
        val body = cleanRenderedBody(renderedBody, validRefUrls)
        val resp = support.postJson(url, body, buildHeaders(config), sameOriginOnly = true)
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "自定义接口返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)

        val immediateVideo = JsonPathExtractor.extractString(parsed, tpl.videoUrlPath).trim()
        val extractedTaskId = JsonPathExtractor.extractString(parsed, tpl.taskIdPath).trim()
        val taskId = extractedTaskId.ifBlank { "sync_${System.currentTimeMillis()}" }

        if (immediateVideo.isBlank() && extractedTaskId.isBlank()) {
            throw AdapterException(resp.code, "自定义接口返回未匹配到 taskId(${tpl.taskIdPath}) 或 videoUrl(${tpl.videoUrlPath})", resp.body)
        }

        return VideoTaskSubmission(
            taskId = taskId,
            pollEndpointHint = extractedTaskId.takeIf { it.isNotBlank() }?.let {
                joinUrl(config.baseUrl, tpl.pollPathTemplate.replace("{{task_id}}", it))
            }.orEmpty(),
            rawResponse = resp.body,
            immediateVideoUrl = if (immediateVideo.isBlank()) "" else requireRemoteVideoUrl(immediateVideo)
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        if (submission.immediateVideoUrl.isNotBlank()) {
            return VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = requireRemoteVideoUrl(submission.immediateVideoUrl),
                rawResponse = submission.rawResponse
            )
        }

        val tpl = config.customTemplate
        val rawPollUrl = submission.pollEndpointHint.ifBlank {
            joinUrl(config.baseUrl, tpl.pollPathTemplate.replace("{{task_id}}", submission.taskId))
        }
        // 轮询地址可能来自历史记录（数据库/备份导入），发请求前必须确认它与配置的 baseUrl 同主机，
        // 否则自定义认证头（如 X-Api-Key）会被发往其他主机。
        val url = requireSameHostUrl(
            candidate = rawPollUrl,
            trustedBaseUrl = config.baseUrl.ifBlank { providerType.defaultBaseUrl },
            fieldLabel = "自定义接口轮询地址"
        )
        val resp = support.get(url, buildHeaders(config), sameOriginOnly = true)
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "自定义接口状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)

        val status = JsonPathExtractor.extractString(parsed, tpl.statusPath).trim()
        val statusLower = status.lowercase()
        val videoUrl = JsonPathExtractor.extractString(parsed, tpl.videoUrlPath).trim()
        if (status.isBlank() && videoUrl.isBlank()) {
            throw AdapterException(
                resp.code,
                "自定义接口状态查询返回缺少 status(${tpl.statusPath}) 与 videoUrl(${tpl.videoUrlPath})",
                resp.body
            )
        }
        val successSet = tpl.successValues.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val failureSet = tpl.failureValues.split(",").map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val inProgressSet = setOf("pending", "queued", "queueing", "submitted", "processing", "running", "in_progress", "preparing")

        return when {
            statusLower in failureSet -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.extractString(parsed, tpl.errorPath)
                    .ifBlank { "自定义模型任务失败 (status=$status)" },
                rawResponse = resp.body
            )

            statusLower in successSet || (videoUrl.isNotBlank() && statusLower !in inProgressSet) -> {
                if (videoUrl.isBlank()) {
                    throw AdapterException(
                        resp.code,
                        "自定义接口渲染完成但未返回视频下载地址(${tpl.videoUrlPath})",
                        resp.body
                    )
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = requireRemoteVideoUrl(videoUrl),
                    rawResponse = resp.body
                )
            }

            else -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PROCESSING,
                progressPercent = 50,
                rawResponse = resp.body
            )
        }
    }

    private fun isRemoteHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult {
        val url = joinUrl(config.baseUrl, config.customTemplate.pollPathTemplate.replace("{{task_id}}", "probe_test"))
        return support.probeEndpoint(url, buildHeaders(config), sameOriginOnly = true)
    }
}
