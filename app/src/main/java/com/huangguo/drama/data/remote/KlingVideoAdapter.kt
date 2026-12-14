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
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class KlingVideoAdapter(
    private val support: HttpAdapterSupport
) : HttpVideoModelAdapter {

    override val providerType = VideoProviderType.KLING

    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        if (requestedSeconds > 5) 10 else 5

    private fun rootUrl(baseUrl: String): String =
        support.stripPathSuffix(baseUrl.ifBlank { providerType.defaultBaseUrl }, "/v1")

    private fun buildAuthToken(config: VideoModelConfig): String {
        val rawKey = config.apiKey.trim()
        val secret = config.secondaryKey.trim()
        if (secret.isNotBlank()) {
            return signJwtHs256(accessKey = rawKey, secretKey = secret)
        }
        if (rawKey.contains("|")) {
            val parts = rawKey.split("|", limit = 2)
            if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                return signJwtHs256(accessKey = parts[0].trim(), secretKey = parts[1].trim())
            }
        }
        return rawKey
    }

    private fun isRemoteHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${buildAuthToken(config)}"
    )

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val validRefUrls = request.referenceImageUrls
            .map { it.trim() }
            .filter { isRemoteHttpUrl(it) }
            .distinct()
        val firstFrame = request.firstFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val lastFrame = request.lastFrameUrl.trim().takeIf { isRemoteHttpUrl(it) }.orEmpty()
        val hasFirstFrame = firstFrame.isNotBlank()
        val hasLastFrame = lastFrame.isNotBlank()
        val effectiveFirstFrame = firstFrame.ifBlank { validRefUrls.firstOrNull().orEmpty() }
        val hasEffectiveFirstFrame = effectiveFirstFrame.isNotBlank()
        val canUseLastFrame = hasLastFrame && hasEffectiveFirstFrame
        val distinctRefPlusFirstCount = buildSet {
            addAll(validRefUrls)
            if (hasFirstFrame) add(firstFrame)
        }.size
        // lastFrameUrl takes precedence over multi-image2video when a first frame is available so image + image_tail are preserved;
        // single reference images without lastFrameUrl are never dropped.
        val isMultiImage = !canUseLastFrame && validRefUrls.isNotEmpty() && distinctRefPlusFirstCount >= 2
        val isI2v = !isMultiImage && hasEffectiveFirstFrame
        val modePath = when {
            isI2v -> "image2video"
            isMultiImage -> "multi-image2video"
            else -> "text2video"
        }
        val endpoint = "${rootUrl(config.baseUrl)}/v1/videos/$modePath"

        val multiImageList = if (isMultiImage) {
            buildList {
                if (hasFirstFrame) {
                    val refSlots = if (firstFrame in validRefUrls.take(MAX_MULTI_REFERENCE_IMAGES)) {
                        MAX_MULTI_REFERENCE_IMAGES
                    } else {
                        MAX_MULTI_REFERENCE_IMAGES - 1
                    }
                    validRefUrls.take(refSlots).forEach { add(it) }
                    if (firstFrame !in this) {
                        add(firstFrame)
                    }
                } else {
                    validRefUrls.take(MAX_MULTI_REFERENCE_IMAGES).forEach { add(it) }
                }
            }
        } else {
            emptyList()
        }

        val resolvedResolution = request.resolution.ifBlank { config.defaultResolution }

        val body = buildJsonObject {
            put("model_name", config.modelName.ifBlank { providerType.defaultModel })
            put("prompt", request.prompt)
            if (request.negativePrompt.isNotBlank()) {
                put("negative_prompt", request.negativePrompt)
            }
            put("duration", resolveRequestedDurationSeconds(request.durationSeconds).toString())
            put("aspect_ratio", request.aspectRatio.ifBlank { "16:9" })
            put("mode", if (resolvedResolution.contains("1080", ignoreCase = true)) "pro" else "std")
            if (isMultiImage) {
                put("image_list", buildJsonArray {
                    multiImageList.forEach { imageUrl ->
                        add(buildJsonObject {
                            put("image", imageUrl)
                        })
                    }
                })
            } else if (isI2v) {
                if (effectiveFirstFrame.isNotBlank()) {
                    put("image", effectiveFirstFrame)
                }
                if (canUseLastFrame) {
                    put("image_tail", lastFrame)
                }
            }
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "可灵返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val code = JsonPathExtractor.extractString(parsed, "code").toIntOrNull() ?: 0
        if (code != 0) {
            val msg = JsonPathExtractor.extractString(parsed, "message").ifBlank { "可灵错误码 $code" }
            throw AdapterException(resp.code, msg, resp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(parsed, "data.task_id", "task_id")
        if (taskId.isBlank()) {
            throw AdapterException(resp.code, "可灵返回缺少 data.task_id", resp.body)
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
            "${rootUrl(config.baseUrl)}/v1/videos/text2video/${submission.taskId}"
        }, config.baseUrl.ifBlank { providerType.defaultBaseUrl }, "视频轮询地址")
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body, retryAfterMs = resp.retryAfterMs)
        }
        val parsed = resp.parsedJson
            ?: throw AdapterException(resp.code, "可灵状态查询返回空响应或非合法 JSON: ${resp.body.take(200)}", resp.body)
        val code = JsonPathExtractor.extractString(parsed, "code").toIntOrNull() ?: 0
        if (code != 0) {
            val msg = JsonPathExtractor.extractString(parsed, "message").ifBlank { "可灵错误码 $code" }
            throw AdapterException(resp.code, msg, resp.body)
        }
        val status = JsonPathExtractor.firstNonBlank(
            parsed,
            "data.task_status",
            "task_status"
        ).trim().lowercase()
        if (status.isBlank()) {
            throw AdapterException(resp.code, "可灵状态查询返回缺少 data.task_status", resp.body)
        }
        val videoUrl = JsonPathExtractor.firstNonBlank(
            parsed,
            "data.task_result.videos[0].url",
            "task_result.videos[0].url"
        ).trim()
        return when (status) {
            "succeed", "succeeded", "completed" -> {
                if (videoUrl.isBlank()) {
                    throw AdapterException(resp.code, "可灵视频渲染完成但未返回视频下载地址", resp.body)
                }
                VideoTaskStatusResult(
                    taskId = submission.taskId,
                    phase = RemoteTaskPhase.SUCCEEDED,
                    progressPercent = 100,
                    videoUrl = requireRemoteVideoUrl(videoUrl),
                    rawResponse = resp.body
                )
            }

            "failed", "error", "canceled", "cancelled" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                errorMessage = JsonPathExtractor.firstNonBlank(
                    resp.parsedJson,
                    "data.task_status_msg",
                    "message"
                ).ifBlank { "可灵视频生成失败" },
                rawResponse = resp.body
            )

            "submitted", "pending" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PENDING,
                progressPercent = 20,
                rawResponse = resp.body
            )

            else -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.PROCESSING,
                progressPercent = 60,
                rawResponse = resp.body
            )
        }
    }

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult {
        val url = "${rootUrl(config.baseUrl)}/v1/videos/text2video/probe_test_id"
        return support.probeEndpoint(url, authHeaders(config))
    }

    companion object {
        private const val MAX_MULTI_REFERENCE_IMAGES = 4

        fun signJwtHs256(accessKey: String, secretKey: String, nowSeconds: Long = System.currentTimeMillis() / 1000L): String {
            val headerJson = """{"alg":"HS256","typ":"JWT"}"""
            val payloadJson = """{"iss":"${JsonPathExtractor.escapeJsonStringContent(accessKey)}","exp":${nowSeconds + 1800},"nbf":${nowSeconds - 5}}"""
            val urlEncoder = Base64.getUrlEncoder().withoutPadding()
            val headerB64 = urlEncoder.encodeToString(headerJson.toByteArray(Charsets.UTF_8))
            val payloadB64 = urlEncoder.encodeToString(payloadJson.toByteArray(Charsets.UTF_8))
            val signingInput = "$headerB64.$payloadB64"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val sigB64 = urlEncoder.encodeToString(mac.doFinal(signingInput.toByteArray(Charsets.UTF_8)))
            return "$signingInput.$sigB64"
        }
    }
}
