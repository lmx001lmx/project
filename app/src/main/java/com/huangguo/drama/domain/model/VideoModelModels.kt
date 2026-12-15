package com.huangguo.drama.domain.model

import com.huangguo.drama.LanOnlyCleartextInterceptor

import kotlinx.serialization.Serializable

@Serializable
data class VideoProviderCapabilities(
    val supportsLastFrame: Boolean = false,
    val supportsMultiRef: Boolean = false,
    val maxReferenceImages: Int = 0,
    val supportsNegativePrompt: Boolean = false,
    val supportsSeed: Boolean = false,
    val supportsAudio: Boolean = false,
    val supportsCameraControl: Boolean = false,
    val supportedDurations: List<Int> = listOf(5),
    val supportedResolutions: List<String> = listOf("720p"),
    val lastFrameExclusiveWithMultiRef: Boolean = true
)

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
    );

    fun capabilities(): VideoProviderCapabilities = when (this) {
        SEEDANCE -> VideoProviderCapabilities(
            supportsLastFrame = true,
            supportsMultiRef = true,
            maxReferenceImages = 4,
            supportsNegativePrompt = false,
            supportsSeed = true,
            supportsAudio = true,
            supportsCameraControl = false,
            supportedDurations = listOf(4, 5, 6, 7, 8, 9, 10),
            supportedResolutions = listOf("480p", "720p", "1080p"),
            lastFrameExclusiveWithMultiRef = true
        )

        KLING -> VideoProviderCapabilities(
            supportsLastFrame = true,
            supportsMultiRef = true,
            maxReferenceImages = 4,
            supportsNegativePrompt = true,
            supportsSeed = false,
            supportsAudio = false,
            supportsCameraControl = false,
            supportedDurations = listOf(5, 10),
            supportedResolutions = listOf("720p", "1080p"),
            lastFrameExclusiveWithMultiRef = true
        )

        HAILUO -> VideoProviderCapabilities(
            supportsLastFrame = false,
            supportsMultiRef = false,
            maxReferenceImages = 0,
            supportsNegativePrompt = false,
            supportsSeed = false,
            supportsAudio = false,
            supportsCameraControl = false,
            supportedDurations = listOf(6, 10),
            supportedResolutions = listOf("768p", "1080p"),
            lastFrameExclusiveWithMultiRef = false
        )

        WANX -> VideoProviderCapabilities(
            supportsLastFrame = false,
            supportsMultiRef = false,
            maxReferenceImages = 0,
            supportsNegativePrompt = true,
            supportsSeed = true,
            supportsAudio = false,
            supportsCameraControl = false,
            supportedDurations = listOf(4, 5, 6, 7, 8, 9, 10),
            supportedResolutions = listOf("480p", "720p", "1080p"),
            lastFrameExclusiveWithMultiRef = false
        )

        RUNWAY -> VideoProviderCapabilities(
            supportsLastFrame = false,
            supportsMultiRef = false,
            maxReferenceImages = 0,
            supportsNegativePrompt = false,
            supportsSeed = true,
            supportsAudio = false,
            supportsCameraControl = false,
            supportedDurations = listOf(5, 10),
            supportedResolutions = listOf("720p", "1080p"),
            lastFrameExclusiveWithMultiRef = false
        )

        CUSTOM_REST -> VideoProviderCapabilities(
            supportsLastFrame = true,
            supportsMultiRef = false,
            maxReferenceImages = 0,
            supportsNegativePrompt = true,
            supportsSeed = true,
            supportsAudio = true,
            supportsCameraControl = true,
            supportedDurations = listOf(4, 5, 6, 8, 10),
            supportedResolutions = listOf("480p", "720p", "1080p"),
            lastFrameExclusiveWithMultiRef = false
        )

        LOCAL_DEMO -> VideoProviderCapabilities(
            supportsLastFrame = false,
            supportsMultiRef = false,
            maxReferenceImages = 0,
            supportsNegativePrompt = false,
            supportsSeed = false,
            supportsAudio = false,
            supportsCameraControl = true,
            supportedDurations = listOf(3, 4, 5, 6, 8, 10),
            supportedResolutions = listOf("720p", "1080p"),
            lastFrameExclusiveWithMultiRef = false
        )
    }
}

@Serializable
enum class ImageProviderType(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    OPENAI_COMPAT(
        id = "openai_compat_img",
        displayName = "OpenAI 兼容文生图 (Flux / 即梦 / Seedream)",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3",
        defaultModel = "doubao-seedream-3-0-t2i-250415"
    ),
    DASHSCOPE_WANX_IMG(
        id = "dashscope_wanx_img",
        displayName = "通义万相文生图 (DashScope)",
        defaultBaseUrl = "https://dashscope.aliyuncs.com",
        defaultModel = "wanx2.1-t2i-turbo"
    ),
    LOCAL_KEYFRAME(
        id = "local_keyframe",
        displayName = "本地演练分镜关键帧 (免Key)",
        defaultBaseUrl = "local://canvas-keyframe",
        defaultModel = "huangguo-keyframe-v1"
    )
}

@Serializable
data class ImageModelConfig(
    val providerType: ImageProviderType = ImageProviderType.LOCAL_KEYFRAME,
    val baseUrl: String = providerType.defaultBaseUrl,
    val modelName: String = providerType.defaultModel,
    val apiKey: String = "",
    val size: String = "720x1280"
) {
    fun isReadyForRemote(): Boolean =
        providerType == ImageProviderType.LOCAL_KEYFRAME || (apiKey.isNotBlank() && baseUrl.isNotBlank())
}

@Serializable
enum class TtsProviderType(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String
) {
    OPENAI_COMPAT_TTS(
        id = "openai_compat_tts",
        displayName = "OpenAI 兼容 TTS (CosyVoice / Edge / 豆包网关)",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "tts-1"
    ),
    FISH_SPEECH(
        id = "fish_speech",
        displayName = "Fish Speech / OpenAudio 情感配音",
        defaultBaseUrl = "https://api.fish.audio",
        defaultModel = "speech-1.6"
    ),
    MINIMAX_TTS(
        id = "minimax_tts",
        displayName = "MiniMax Speech-02 情感配音",
        defaultBaseUrl = "https://api.minimaxi.chat/v1",
        defaultModel = "speech-02-hd"
    ),
    DASHSCOPE_COSYVOICE(
        id = "dashscope_cosyvoice",
        displayName = "阿里百炼 CosyVoice",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/api/v1",
        defaultModel = "cosyvoice-v2"
    ),
    LOCAL_SYNTH_TTS(
        id = "local_synth_tts",
        displayName = "本地 Android TTS 录音导出 (免Key)",
        defaultBaseUrl = "local://android-tts",
        defaultModel = "android-tts-wav"
    )
}

@Serializable
data class TtsModelConfig(
    val providerType: TtsProviderType = TtsProviderType.LOCAL_SYNTH_TTS,
    val baseUrl: String = providerType.defaultBaseUrl,
    val modelName: String = providerType.defaultModel,
    val apiKey: String = "",
    val defaultVoiceId: String = "alloy",
    val speed: Float = 1.08f
)

@Serializable
enum class LipSyncProviderType(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String
) {
    KLING_LIPSYNC(
        id = "kling_lipsync",
        displayName = "可灵 AI 对口型 (Lip-Sync)",
        defaultBaseUrl = "https://api.klingai.com"
    ),
    MUSETALK_COMPAT(
        id = "musetalk_compat",
        displayName = "MuseTalk 1.5 自建网关",
        defaultBaseUrl = "http://127.0.0.1:8000"
    ),
    FAL_LATENTSYNC(
        id = "fal_latentsync",
        displayName = "fal.ai LatentSync 真人对口型",
        defaultBaseUrl = "https://queue.fal.run"
    ),
    DISABLED(
        id = "disabled",
        displayName = "关闭自动对口型",
        defaultBaseUrl = ""
    )
}

@Serializable
data class LipSyncModelConfig(
    val providerType: LipSyncProviderType = LipSyncProviderType.DISABLED,
    val baseUrl: String = providerType.defaultBaseUrl,
    val apiKey: String = "",
    val secondaryKey: String = ""
)

@Serializable
enum class ImageHostMode(val id: String, val displayName: String) {
    CUSTOM_MULTIPART("custom_multipart", "自定义 Multipart 图床"),
    PRESIGNED_PUT("presigned_put", "OSS / COS 预签名直传 (PUT)"),
    LITTERBOX_FREE("litterbox_free", "免配置免费临时图床 (24h)")
}

@Serializable
data class ImageHostConfig(
    val uploadUrl: String = "",
    val apiKey: String = "",
    val authHeaderName: String = "Authorization",
    val authValuePrefix: String = "Bearer ",
    val formFieldName: String = "file",
    val responseUrlJsonPath: String = "data.url",
    val mode: ImageHostMode = ImageHostMode.CUSTOM_MULTIPART,
    val publicUrlOverride: String = ""
)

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
        providerType == VideoProviderType.LOCAL_DEMO ||
            (baseUrl.isNotBlank() && (
                apiKey.isNotBlank() ||
                    (providerType == VideoProviderType.CUSTOM_REST && LanOnlyCleartextInterceptor.isLanOrLocalUrl(baseUrl))
                ))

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
    val secondaryColor: Long = 0xFFEA580C,
    val generateAudio: Boolean = false,
    val referenceImageUrls: List<String> = emptyList(),
    val keyframeLocalPath: String = "",
    val cameraMovement: String = "PUSH_IN",
    val seed: Long? = null,
    val fps: Int? = null,
    val cfgScale: Float? = null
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

@Serializable
data class ActualCostLedgerEntry(
    val id: String,
    val timestamp: Long,
    val shotId: String,
    val providerId: String,
    val providerName: String,
    val modelName: String,
    val action: String,
    val durationSeconds: Int,
    val amountCny: Double,
    val attempt: Int = 1,
    val outcome: String = "SUCCEEDED",
    val httpCode: Int = 0,
    val taskId: String = "",
    val errorMessage: String = "",
    val costBasis: String = "provider_rate_estimate",
    val stage: String = "VIDEO",
    val projectId: String = "",
    val episodeId: String = "",
    val quantity: Double = 0.0,
    val unit: String = "sec",
    val reservationId: String = "",
    val operationId: String = "",
    // Batch ledger identity, independent from the per-step operation that produced the entry.
    val batchOperationId: String = "",
    // A project copy retains its own remapped history, but shares the original payment.
    val historicalCopy: Boolean = false
)
