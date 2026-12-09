package com.huangguo.drama.data.remote

import com.huangguo.drama.domain.model.RemoteTaskPhase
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

    override suspend fun submitTask(
        config: VideoModelConfig,
        request: VideoGenerationRequest
    ): VideoTaskSubmission {
        if (!outputDir.exists()) outputDir.mkdirs()
        val outFile = File(outputDir, "shot_${request.shotId}_${System.currentTimeMillis()}.mp4")
        try {
            synthesizer.synthesizeVerticalClip(
                outputFile = outFile,
                titleLabel = request.shotLabel.ifBlank { "黄果短剧 AI 演练" },
                scenePrompt = request.prompt,
                dialogue = request.dialogueOverlay,
                durationSeconds = request.durationSeconds.coerceIn(3, 8),
                accentColor = request.accentColor,
                secondaryColor = request.secondaryColor,
                keyframeLocalPath = request.keyframeLocalPath,
                cameraMovement = request.cameraMovement
            )
        } catch (t: Throwable) {
            runCatching { if (outFile.exists()) outFile.delete() }
            throw t
        }
        val uri = outFile.absolutePath
        val escapedUri = JsonPathExtractor.escapeJsonStringContent(uri)
        return VideoTaskSubmission(
            taskId = "local_${request.shotId}",
            immediateVideoUrl = uri,
            rawResponse = """{"status":"succeeded","local_file":"$escapedUri"}"""
        )
    }

    override suspend fun pollStatus(
        config: VideoModelConfig,
        submission: VideoTaskSubmission
    ): VideoTaskStatusResult = VideoTaskStatusResult(
        taskId = submission.taskId,
        phase = RemoteTaskPhase.SUCCEEDED,
        progressPercent = 100,
        videoUrl = submission.immediateVideoUrl,
        rawResponse = submission.rawResponse
    )

    override suspend fun testConnection(config: VideoModelConfig): ConnectionTestResult =
        ConnectionTestResult(
            success = true,
            httpCode = 200,
            message = "本地 MediaCodec H.264 竖屏合成引擎就绪 (免Key)",
            latencyMs = 4
        )
}
