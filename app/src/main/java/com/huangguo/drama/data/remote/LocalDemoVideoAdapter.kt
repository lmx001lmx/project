package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
import com.huangguo.drama.domain.model.VideoAspectRatio
import com.huangguo.drama.domain.model.VideoGenerationRequest
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import com.huangguo.drama.domain.model.VideoTaskStatusResult
import com.huangguo.drama.domain.model.VideoTaskSubmission
import com.huangguo.drama.media.LocalDramaVideoSynthesizer
import java.io.File

class LocalDemoVideoAdapter(
    private val synthesizer: LocalDramaVideoSynthesizer,
    private val outputDir: File
) : VideoModelAdapter {

    override val providerType = VideoProviderType.LOCAL_DEMO

    override fun resolveRequestedDurationSeconds(requestedSeconds: Int): Int =
        requestedSeconds.coerceIn(3, 8)

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        if (!outputDir.exists()) outputDir.mkdirs()
        val safeShotId = request.shotId.trim()
            .replace(Regex("[^a-zA-Z0-9_-]"), "_")
            .trim('_')
            .ifBlank { "demo" }
        val resolvedAspect = VideoAspectRatio.fromRatio(request.aspectRatio)
        val outFile = File.createTempFile("shot_${safeShotId}_", ".mp4", outputDir)
        try {
            synthesizer.synthesizeVerticalClip(
                outputFile = outFile,
                titleLabel = request.shotLabel.trim().ifBlank { "黄果短剧 AI 演练" },
                scenePrompt = request.prompt.trim().ifBlank { "电影感 16:9 实拍演练画面" },
                dialogue = request.dialogueOverlay,
                durationSeconds = resolveRequestedDurationSeconds(request.durationSeconds),
                accentColor = request.accentColor,
                secondaryColor = request.secondaryColor,
                width = resolvedAspect.width,
                height = resolvedAspect.height,
                keyframeLocalPath = request.keyframeLocalPath,
                cameraMovement = request.cameraMovement,
                aspectRatio = resolvedAspect.ratio
            )
        } catch (t: Throwable) {
            runCatching { if (outFile.exists()) outFile.delete() }
            throw t
        }
        val uri = outFile.absolutePath
        val escapedUri = JsonPathExtractor.escapeJsonStringContent(uri)
        val taskIdSuffix = request.shotId.trim().ifBlank { safeShotId }
        return VideoTaskSubmission(
            taskId = "local_$taskIdSuffix",
            immediateVideoUrl = uri,
            rawResponse = """{"status":"succeeded","local_file":"$escapedUri"}"""
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult {
        val localUrl = submission.immediateVideoUrl.trim()
        if (localUrl.isBlank()) {
            return VideoTaskStatusResult(
                taskId = submission.taskId,
                phase = RemoteTaskPhase.FAILED,
                progressPercent = 0,
                errorMessage = "本地演练视频路径为空",
                rawResponse = submission.rawResponse
            )
        }
        return VideoTaskStatusResult(
            taskId = submission.taskId,
            phase = RemoteTaskPhase.SUCCEEDED,
            progressPercent = 100,
            videoUrl = localUrl,
            rawResponse = submission.rawResponse
        )
    }

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
        ConnectionTestResult(
            success = true,
            httpCode = 200,
            message = "本地 MediaCodec H.264 竖屏合成引擎就绪 (免Key)",
            latencyMs = 4
        )
}
