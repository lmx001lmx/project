package com.huangguo.drama.data.remote

import android.util.Base64
import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class KlingVideoAdapter(
    private val support: HttpAdapterSupport
) : VideoModelAdapter {

    override val providerType = VideoProviderType.KLING

    private fun rootUrl(baseUrl: String): String =
        support.normalizeBaseUrl(baseUrl).removeSuffix("/v1")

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

    private fun authHeaders(config: VideoModelConfig): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${buildAuthToken(config)}"
    )

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        val isI2v = request.firstFrameUrl.isNotBlank()
        val modePath = if (isI2v) "image2video" else "text2video"
        val endpoint = "${rootUrl(config.baseUrl)}/v1/videos/$modePath"

        val body = buildJsonObject {
            put("model_name", config.modelName.ifBlank { providerType.defaultModel })
            put("prompt", request.prompt)
            if (request.negativePrompt.isNotBlank()) {
                put("negative_prompt", request.negativePrompt)
            }
            put("duration", if (request.durationSeconds >= 8) "10" else "5")
            put("aspect_ratio", request.aspectRatio.ifBlank { "9:16" })
            put("mode", if (config.defaultResolution.contains("1080", ignoreCase = true)) "pro" else "std")
            if (isI2v) {
                put("image", request.firstFrameUrl)
                if (request.lastFrameUrl.isNotBlank()) {
                    put("image_tail", request.lastFrameUrl)
                }
            }
        }.toString()

        val resp = support.postJson(endpoint, body, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }
        val code = JsonPathExtractor.extractString(resp.parsedJson, "code").toIntOrNull() ?: 0
        if (code != 0) {
            val msg = JsonPathExtractor.extractString(resp.parsedJson, "message").ifBlank { "可灵错误码 $code" }
            throw AdapterException(resp.code, msg, resp.body)
        }
        val taskId = JsonPathExtractor.firstNonBlank(resp.parsedJson, "data.task_id", "task_id")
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
        val url = submission.pollEndpointHint.ifBlank {
            "${rootUrl(config.baseUrl)}/v1/videos/text2video/${submission.taskId}"
        }
        val resp = support.get(url, authHeaders(config))
        if (!resp.isSuccessful) {
            throw AdapterException(resp.code, support.extractErrorMessage(resp), resp.body)
        }
        val status = JsonPathExtractor.firstNonBlank(
            resp.parsedJson,
            "data.task_status",
            "task_status"
        ).lowercase()
        val videoUrl = JsonPathExtractor.firstNonBlank(
            resp.parsedJson,
            "data.task_result.videos[0].url",
            "task_result.videos[0].url"
        )
        return when (status) {
            "succeed", "succeeded", "completed" -> VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.SUCCEEDED,
                progressPercent = 100,
                videoUrl = videoUrl,
                rawResponse = resp.body
            )

            "failed", "error" -> VideoTaskStatusResult(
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
        fun signJwtHs256(accessKey: String, secretKey: String, nowSeconds: Long = System.currentTimeMillis() / 1000L): String {
            val headerJson = """{"alg":"HS256","typ":"JWT"}"""
            val payloadJson = """{"iss":"${JsonPathExtractor.escapeJsonStringContent(accessKey)}","exp":${nowSeconds + 1800},"nbf":${nowSeconds - 5}}"""
            val encoderFlags = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
            val headerB64 = Base64.encodeToString(headerJson.toByteArray(Charsets.UTF_8), encoderFlags)
            val payloadB64 = Base64.encodeToString(payloadJson.toByteArray(Charsets.UTF_8), encoderFlags)
            val signingInput = "$headerB64.$payloadB64"
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(secretKey.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val sigB64 = Base64.encodeToString(mac.doFinal(signingInput.toByteArray(Charsets.UTF_8)), encoderFlags)
            return "$signingInput.$sigB64"
        }
    }
}
