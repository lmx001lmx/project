package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class VideoProviderType(
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val description: String,
    val supportsImageToVideo: Boolean = true,
    val supportsLastFrame: Boolean = false,
    val requiresApiKey: Boolean = true
) {
    SEEDANCE(
        id = "seedance",
        displayName = "即梦 / 火山方舟 Seedance",
        shortBadge = "Seedance",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-seedance-1-0-pro-250528",
        description = "字节火山方舟视频生成，支持9:16竖屏、首尾帧控制及音频直出",
        supportsImageToVideo = true,
        supportsLastFrame = true
    ),
    KLING(
        id = "kling",
        displayName = "可灵 AI (Kling)",
        shortBadge = "可灵AI",
        defaultBaseUrl = "https://api.klingai.com",
        defaultModel = "kling-v2-master",
        description = "快手可灵视频大模型，支持API Key或AccessKey|SecretKey双签JWT",
        supportsImageToVideo = true,
        supportsLastFrame = true
    ),
    HAILUO(
        id = "hailuo",
        displayName = "海螺 AI (MiniMax Hailuo)",
        shortBadge = "海螺AI",
        defaultBaseUrl = "https://api.minimaxi.com",
        defaultModel = "MiniMax-Hailuo-2.3",
        description = "MiniMax海螺视频生成，擅长人物表情微动作与运镜指令",
        supportsImageToVideo = true,
        supportsLastFrame = false
    ),
    WANX(
        id = "wanx",
        displayName = "通义万相 (DashScope)",
        shortBadge = "通义万相",
        defaultBaseUrl = "https://dashscope.aliyuncs.com",
        defaultModel = "wan2.1-t2v-turbo",
        description = "阿里云百炼异步视频合成接口，支持文生/图生竖屏720*1280",
        supportsImageToVideo = true,
        supportsLastFrame = false
    ),
    RUNWAY(
        id = "runway",
        displayName = "Runway Gen-3 / Gen-4",
        shortBadge = "Runway",
        defaultBaseUrl = "https://api.dev.runwayml.com",
        defaultModel = "gen4_turbo",
        description = "Runway 官方 API v1，支持高质感电影级图生视频与文生视频",
        supportsImageToVideo = true,
        supportsLastFrame = false
    ),
    CUSTOM_REST(
        id = "custom_rest",
        displayName = "自定义 REST / 中转网关",
        shortBadge = "自定义",
        defaultBaseUrl = "https://api.openai-proxy.example.com",
        defaultModel = "sora-2",
        description = "通过可编辑JSON模板对接任意中转站、fal.ai、Replicate或ComfyUI网关",
        supportsImageToVideo = true,
        supportsLastFrame = false
    ),
    LOCAL_DEMO(
        id = "local_demo",
        displayName = "本地演练合成引擎 (免Key)",
        shortBadge = "本地渲染",
        defaultBaseUrl = "local://mediacodec",
        defaultModel = "huangguo-canvas-avc-v1",
        description = "内置MediaCodec H.264竖屏MP4引擎，无网络/无Key也可完整演练短剧工作台与播控",
        supportsImageToVideo = true,
        supportsLastFrame = false,
        requiresApiKey = false
    )
}

@Serializable
data class CustomApiTemplate(
    val submitPath: String = "/v1/videos/generations",
    val pollPathTemplate: String = "/v1/videos/generations/{{task_id}}",
    val authHeaderName: String = "Authorization",
    val authValuePrefix: String = "Bearer ",
    val extraHeadersJson: String = "{}",
    val requestBodyTemplate: String = """
        {
          "model": "{{model}}",
          "prompt": "{{prompt}}",
          "aspect_ratio": "{{aspect_ratio}}",
          "duration": {{duration}},
          "image_url": "{{image_url}}"
        }
    """.trimIndent(),
    val taskIdPath: String = "id",
    val statusPath: String = "status",
    val successValues: String = "succeeded,completed,succeed,SUCCESS",
    val failureValues: String = "failed,error,FAILED,FAIL",
    val videoUrlPath: String = "video_url",
    val errorPath: String = "error.message"
)

@Serializable
data class VideoModelConfig(
    val providerType: VideoProviderType,
    val enabled: Boolean = true,
    val baseUrl: String = providerType.defaultBaseUrl,
    val modelName: String = providerType.defaultModel,
    val apiKey: String = "",
    val secondaryKey: String = "", // Optional SecretKey for Kling AK|SK
    val defaultResolution: String = "720p",
    val defaultDuration: Int = 5,
    val pollIntervalMs: Long = 3000L,
    val maxPollAttempts: Int = 80,
    val customTemplate: CustomApiTemplate = CustomApiTemplate()
) {
    fun isReadyForRemote(): Boolean =
        providerType == VideoProviderType.LOCAL_DEMO || (apiKey.isNotBlank() && baseUrl.isNotBlank())

    fun maskedKey(): String = when {
        apiKey.isBlank() -> "未配置"
        apiKey.length <= 8 -> "****"
        else -> "${apiKey.take(4)}****${apiKey.takeLast(4)}"
    }
}

@Serializable
data class LlmModelConfig(
    val providerLabel: String = "DeepSeek / OpenAI 兼容编剧模型",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val modelName: String = "deepseek-chat",
    val apiKey: String = "",
    val temperature: Float = 0.8f
)

@Serializable
data class VideoGenerationRequest(
    val shotId: String,
    val prompt: String,
    val negativePrompt: String = "模糊, 畸变, 多余手指, 水印, 画面撕裂",
    val aspectRatio: String = "9:16",
    val durationSeconds: Int = 5,
    val resolution: String = "720p",
    val firstFrameUrl: String = "",
    val lastFrameUrl: String = "",
    val dialogueOverlay: String = "",
    val shotLabel: String = "",
    val accentColor: Long = 0xFFFFB800,
    val secondaryColor: Long = 0xFFEA580C
)

@Serializable
data class VideoTaskSubmission(
    val taskId: String,
    val pollEndpointHint: String = "",
    val rawResponse: String = "",
    val immediateVideoUrl: String = ""
)

@Serializable
enum class RemoteTaskPhase {
    PENDING,
    PROCESSING,
    SUCCEEDED,
    FAILED
}

@Serializable
data class VideoTaskStatusResult(
    val taskId: String,
    val phase: RemoteTaskPhase,
    val progressPercent: Int = 0,
    val videoUrl: String = "",
    val errorMessage: String = "",
    val rawResponse: String = ""
)

@Serializable
data class TaskLogEntry(
    val id: String,
    val timestamp: Long,
    val providerName: String,
    val shotId: String,
    val action: String, // e.g. "SUBMIT", "POLL", "DOWNLOAD", "TEST"
    val httpCode: Int = 0,
    val success: Boolean,
    val message: String,
    val rawSnippet: String = ""
)
