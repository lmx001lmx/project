package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

class LipSyncService(
    private val support: HttpAdapterSupport,
    private val outputDir: File
) {

    suspend fun applyLipSync(
        config: LipSyncModelConfig,
        videoUrl: String,
        audioUrl: String,
        shotId: String,
        pollIntervalMs: Long = 3000L,
        maxAttempts: Int = 60
    ): File {
        if (config.providerType == LipSyncProviderType.DISABLED) {
            throw IllegalStateException("对口型服务未启用")
        }
        if (videoUrl.isBlank() || audioUrl.isBlank()) {
            throw IllegalArgumentException("对口型视频与音频 URL 不能为空")
        }

        return when (config.providerType) {
            LipSyncProviderType.KLING_LIPSYNC -> {
                applyKlingLipSync(config, videoUrl, audioUrl, shotId, pollIntervalMs, maxAttempts)
            }

            LipSyncProviderType.MUSETALK_COMPAT -> {
                applyMuseTalkCompat(config, videoUrl, audioUrl, shotId, pollIntervalMs, maxAttempts)
            }

            LipSyncProviderType.DISABLED -> {
                throw IllegalStateException("对口型服务未启用")
            }
        }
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
        val headers = klingAuthHeaders(config)

        val submitBody = buildJsonObject {
            putJsonObject("input") {
                put("video_url", videoUrl)
                put("audio_url", audioUrl)
                put("mode", "audio2video")
            }
        }.toString()

        val submitResp = support.postJson(endpoint, submitBody, headers)
        if (!submitResp.isSuccessful) {
            throw AdapterException(submitResp.code, support.extractErrorMessage(submitResp), submitResp.body)
        }
        val code = JsonPathExtractor.extractString(submitResp.parsedJson, "code").toIntOrNull() ?: 0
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
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 0 until attempts) {
            val pollResp = support.get(pollUrl, headers)
            if (!pollResp.isSuccessful) {
                throw AdapterException(pollResp.code, support.extractErrorMessage(pollResp), pollResp.body)
            }
            val pollCode = JsonPathExtractor.extractString(pollResp.parsedJson, "code").toIntOrNull() ?: 0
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
                    return downloadVideo(resultUrl, shotId)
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
                    if (attempt < attempts - 1 && pollIntervalMs > 0L) {
                        delay(pollIntervalMs)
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

        val submitResp = support.postJson(endpoint, submitBody, headers)
        if (!submitResp.isSuccessful) {
            throw AdapterException(submitResp.code, support.extractErrorMessage(submitResp), submitResp.body)
        }

        val immediateUrl = JsonPathExtractor.firstNonBlank(
            submitResp.parsedJson,
            "video_url",
            "data.video_url",
            "output.video_url"
        )
        if (immediateUrl.isNotBlank()) {
            return downloadVideo(immediateUrl, shotId)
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
        val attempts = maxAttempts.coerceAtLeast(1)
        for (attempt in 0 until attempts) {
            val pollResp = support.get(pollUrl, headers)
            if (!pollResp.isSuccessful) {
                throw AdapterException(pollResp.code, support.extractErrorMessage(pollResp), pollResp.body)
            }
            val status = JsonPathExtractor.firstNonBlank(
                pollResp.parsedJson,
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
                    return downloadVideo(resultUrl, shotId)
                }

                else -> {
                    if (attempt < attempts - 1 && pollIntervalMs > 0L) {
                        delay(pollIntervalMs)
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
            secret.isNotBlank() -> KlingVideoAdapter.signJwtHs256(accessKey = rawKey, secretKey = secret)
            rawKey.contains("|") -> {
                val parts = rawKey.split("|", limit = 2)
                if (parts[0].isNotBlank() && parts[1].isNotBlank()) {
                    KlingVideoAdapter.signJwtHs256(accessKey = parts[0].trim(), secretKey = parts[1].trim())
                } else {
                    rawKey
                }
            }
            else -> rawKey
        }
        return mapOf("Authorization" to "Bearer $token")
    }

    private suspend fun downloadVideo(videoUrl: String, shotId: String): File = withContext(Dispatchers.IO) {
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }
        val targetFile = File(outputDir, "lipsync_${shotId}.mp4")
        val tmpFile = File(outputDir, "lipsync_${shotId}_${System.currentTimeMillis()}.tmp")
        val request = Request.Builder().url(videoUrl).get().build()
        try {
            support.executeCancellable(request) { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    throw AdapterException(
                        httpCode = response.code,
                        message = "对口型视频下载失败 HTTP ${response.code}",
                        rawBody = errBody
                    )
                }
                val body = response.body
                    ?: throw AdapterException(response.code, "对口型视频下载响应体为空")
                FileOutputStream(tmpFile).use { fos ->
                    body.byteStream().use { input ->
                        input.copyTo(fos)
                    }
                }
            }
            if (!tmpFile.exists() || tmpFile.length() == 0L) {
                throw AdapterException(200, "下载的对口型视频文件为空")
            }
            if (targetFile.exists() && !targetFile.delete()) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            } else if (!tmpFile.renameTo(targetFile)) {
                tmpFile.copyTo(targetFile, overwrite = true)
                tmpFile.delete()
            }
            targetFile
        } catch (t: Throwable) {
            runCatching { if (tmpFile.exists()) tmpFile.delete() }
            throw t
        }
    }
}
