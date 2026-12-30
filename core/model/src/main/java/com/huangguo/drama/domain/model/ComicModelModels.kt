package com.huangguo.drama.domain.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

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
    COMFYUI(
        id = "comfyui_local",
        displayName = "ComfyUI 工作流 (可控批量生图)",
        defaultBaseUrl = "http://127.0.0.1:8188",
        defaultModel = "sd_xl_base_1.0.safetensors"
    ),
    LOCAL_KEYFRAME(
        id = "local_keyframe",
        displayName = "本地演练漫画画稿 (免Key)",
        defaultBaseUrl = "local://canvas-keyframe",
        defaultModel = "huangguo-keyframe-v1"
    );

    val requiresApiKey: Boolean
        get() = this != LOCAL_KEYFRAME && this != COMFYUI
}

/**
 * 显式指定底层生图模型协议族，用于中转站使用路由别名（如 group/t、group/2）时
 * 绕过模型 ID 关键字正则，强制走对应的提示词预算、去写实/去负向策略与请求体协议。
 */
@Serializable
enum class ImageModelFamily(
    val label: String,
    val hint: String
) {
    AUTO("自动识别", "按模型 ID 关键字自动匹配"),
    GPT_IMAGE_26_SUNBURST("GPT Image 2.6 Sunburst", "强制按 Sunburst 协议：1600 字符预算、保留半写实厚涂、支持蒙版与 input_fidelity"),
    AGNES_IMAGE_25_FLASH("Agnes Image 2.5 Flash", "强制按 Agnes 2.5 Flash 协议：size 档位 + ratio、去写实偏置、前置画风、剥离 Story Bible 与负面词")
}

/** Profiles set the idle limit. Each transport has its own total deadline. */
object ModelTimeout {
    const val DEFAULT_SECONDS = 300
    val IDLE_SECONDS = 15..1800
    const val STREAM_SECONDS = 1800
    const val REQUEST_SECONDS = 600
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ImageModelConfig(
    val providerType: ImageProviderType = ImageProviderType.LOCAL_KEYFRAME,
    val baseUrl: String = providerType.defaultBaseUrl,
    val modelName: String = providerType.defaultModel,
    val apiKey: String = "",
    val size: String = "960x1280",
    val useImageArray: Boolean = false,
    val comfyUi: ComfyUiConfig = ComfyUiConfig(),
    /** Send OpenAI-compatible reference images directly as multipart files to /images/edits (no image host needed). */
    val useEditsDirectUpload: Boolean = false,
    /** Configurable reference image cap (0..10) when [useEditsDirectUpload] is enabled for OPENAI_COMPAT. */
    val maxReferenceImages: Int = DEFAULT_CLOUD_REFERENCE_LIMIT,
    /** Configurable retry count (0..10) for retryable image generation failures. */
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
    /** Configurable max concurrent image generation requests (1..50). */
    val maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    /** Stop scheduling a batch after this many consecutive image failures (1..20). */
    val maxConsecutiveFailures: Int = DEFAULT_MAX_CONSECUTIVE_FAILURES,
    // Supplied by the active slot. Never persist its identity in legacy settings or backups.
    @kotlinx.serialization.Transient val rpmBucketKey: String = "",
    @kotlinx.serialization.Transient val rpmLimit: Int = 0,
    @kotlinx.serialization.Transient val timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS,
    /** Explicit gateway selection: a LAN IP or route alias cannot identify Magpie reliably. */
    val magpieMode: Boolean = false,
    /** Optional OpenAI-compatible quality hint (e.g. "low", "medium", "high", "auto"); omitted when blank. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val quality: String = "",
    /** Optional OpenAI-compatible output format (e.g. "png", "jpeg", "webp"); omitted when blank. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val outputFormat: String = "",
    /** Optional /images/edits input fidelity (e.g. "high", "low" for gpt-image-*); omitted when blank. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val inputFidelity: String = "",
    /** Explicit underlying model family override for relay aliases (e.g. group/t, group/2). */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val modelFamily: ImageModelFamily = ImageModelFamily.AUTO
) {
    fun usesMagpie(): Boolean = providerType == ImageProviderType.OPENAI_COMPAT && magpieMode

    fun gptImageGeneration(): String? = when (modelFamily) {
        ImageModelFamily.GPT_IMAGE_26_SUNBURST -> "2"
        ImageModelFamily.AGNES_IMAGE_25_FLASH -> null
        ImageModelFamily.AUTO -> GPT_IMAGE.find(modelName.trim())?.groupValues?.get(1)
    }

    fun isAgnesImage(): Boolean = when (modelFamily) {
        ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
        ImageModelFamily.GPT_IMAGE_26_SUNBURST -> false
        ImageModelFamily.AUTO -> {
            val m = modelName.trim().lowercase()
            m.contains("agnes-image") || m.startsWith("agnes-") || m.contains("/agnes-")
        }
    }

    fun isAgnes25Flash(): Boolean = when (modelFamily) {
        ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
        ImageModelFamily.GPT_IMAGE_26_SUNBURST -> false
        ImageModelFamily.AUTO -> {
            val m = modelName.trim().lowercase().replace('.', '-')
            isAgnesImage() && (m.contains("2-5") || m.contains("2-1"))
        }
    }

    fun supportsAgnesRatioParam(): Boolean = when (modelFamily) {
        ImageModelFamily.AGNES_IMAGE_25_FLASH -> true
        ImageModelFamily.GPT_IMAGE_26_SUNBURST -> false
        ImageModelFamily.AUTO -> {
            val m = modelName.trim().lowercase().replace('.', '-')
            isAgnesImage() && m.contains("2-5")
        }
    }

    fun usesReferenceMask(): Boolean = usesMagpie() && gptImageGeneration() == null

    fun sizeForProfile(profileSize: String?, magpie: Boolean): String {
        profileSize?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        // Avoid leaking gateway tier names to an unrelated profile that only accepts pixels.
        return if (!magpie && usesMagpie() && size.trim().endsWith("K", true)) "960x1280" else size
    }

    fun isReadyForRemote(): Boolean = when (providerType) {
        ImageProviderType.LOCAL_KEYFRAME -> true
        ImageProviderType.COMFYUI -> baseUrl.trim().let {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
        else -> apiKey.isNotBlank() && baseUrl.isNotBlank()
    }

    fun usesLocalAssetUpload(): Boolean =
        providerType == ImageProviderType.COMFYUI ||
            (providerType == ImageProviderType.OPENAI_COMPAT && (useEditsDirectUpload || magpieMode))

    fun effectiveReferenceLimit(): Int = when (providerType) {
        ImageProviderType.COMFYUI -> comfyUi.effectiveReferenceBudget()
        ImageProviderType.LOCAL_KEYFRAME -> 0
        // Legacy JSON defaults maxReferenceImages to 4; explicit user raises (5..10) are honored even without magpie/direct-edits flags.
        ImageProviderType.OPENAI_COMPAT -> maxReferenceImages.coerceIn(0, MAX_DIRECT_EDIT_REFERENCE_LIMIT)
        ImageProviderType.DASHSCOPE_WANX_IMG -> maxReferenceImages.coerceIn(0, DEFAULT_CLOUD_REFERENCE_LIMIT)
    }

    fun effectiveMaxRetries(): Int = maxRetries.coerceIn(0, MAX_RETRIES_LIMIT)

    fun effectiveMaxConcurrency(): Int = maxConcurrency.coerceIn(1, MAX_CONCURRENCY_LIMIT)

    fun effectiveMaxConsecutiveFailures(): Int =
        maxConsecutiveFailures.coerceIn(1, MAX_CONSECUTIVE_FAILURES_LIMIT)

    fun sameBillingRoute(other: ImageModelConfig?): Boolean =
        other != null &&
            providerType == other.providerType &&
            baseUrl == other.baseUrl &&
            modelName == other.modelName &&
            apiKey == other.apiKey &&
            size == other.size &&
            useImageArray == other.useImageArray &&
            comfyUi == other.comfyUi &&
            useEditsDirectUpload == other.useEditsDirectUpload &&
            magpieMode == other.magpieMode &&
            maxReferenceImages == other.maxReferenceImages &&
            quality == other.quality &&
            outputFormat == other.outputFormat &&
            inputFidelity == other.inputFidelity &&
            modelFamily == other.modelFamily

    companion object {
        private val GPT_IMAGE = Regex("""(?:^|[/:])gpt-image-(\d+)(?:[-./:]|$)""", RegexOption.IGNORE_CASE)
        const val DEFAULT_CLOUD_REFERENCE_LIMIT: Int = 4
        const val MAX_DIRECT_EDIT_REFERENCE_LIMIT: Int = 10
        const val DEFAULT_MAX_RETRIES: Int = 3
        const val MAX_RETRIES_LIMIT: Int = 10
        const val DEFAULT_MAX_CONCURRENCY: Int = 2
        const val MAX_CONCURRENCY_LIMIT: Int = 50
        const val DEFAULT_MAX_CONSECUTIVE_FAILURES: Int = 4
        const val MAX_CONSECUTIVE_FAILURES_LIMIT: Int = 20
    }
}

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
data class LlmModelConfig(
    val providerLabel: String = "DeepSeek / OpenAI 兼容漫改编剧模型",
    val baseUrl: String = "https://api.deepseek.com/v1",
    val modelName: String = "deepseek-chat",
    val apiKey: String = "",
    val temperature: Float = 0.8f,
    val providerKindId: String = "",
    @kotlinx.serialization.Transient val timeoutSec: Int = ModelTimeout.DEFAULT_SECONDS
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
data class ImageRequestInfo(
    val size: String,
    val referenceCount: Int,
    val submittedSeed: Long?,
    val endpoint: String,
    val nativeMask: Boolean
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
    val durationSeconds: Int = 0,
    val amountCny: Double,
    val attempt: Int = 1,
    val outcome: String = "SUCCEEDED",
    val httpCode: Int = 0,
    val taskId: String = "",
    val errorMessage: String = "",
    val costBasis: String = "provider_rate_estimate",
    val stage: String = "IMAGE",
    val projectId: String = "",
    val episodeId: String = "",
    val quantity: Double = 1.0,
    val unit: String = "image",
    val reservationId: String = "",
    val operationId: String = "",
    // Batch ledger identity, independent from the per-step operation that produced the entry.
    val batchOperationId: String = "",
    // A project copy retains its own remapped history, but shares the original payment.
    val historicalCopy: Boolean = false,
    val imageRequest: ImageRequestInfo? = null
)
