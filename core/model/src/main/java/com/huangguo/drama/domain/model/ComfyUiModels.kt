package com.huangguo.drama.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class ComfyUiSeedMode(val label: String) {
    LOCKED("锁定种子"),
    INCREMENT("按格递增"),
    RANDOM("每格随机")
}

@Serializable
enum class ComfyUiConditionSource(val label: String) {
    AUTO("自动（优先上一格/场景）"),
    PREVIOUS_PANEL("上一格 / 上一话尾格"),
    SCENE_REF("场景参考图"),
    CHARACTER_REF("主角参考图")
}

@Serializable
data class ComfyUiLoraEntry(
    val name: String,
    val modelWeight: Float = 0.8f,
    val clipWeight: Float = 0.8f,
    /** Blank means global style LoRA applied to every panel; non-blank applies only when that character appears. */
    val characterName: String = "",
    val enabled: Boolean = true
)

@Serializable
enum class ComfyUiControlNetPreprocessor(val label: String, val nodeClass: String) {
    NONE("无预处理（直连原图）", ""),
    LINEART("线稿提取 Lineart", "LineArtPreprocessor"),
    LINEART_ANIME("动漫线稿 AnimeLineart", "AnimeLineArtPreprocessor"),
    SOFTEDGE("柔边提取 SoftEdge", "HEDPreprocessor"),
    DEPTH("深度图 Depth", "DepthAnythingV2Preprocessor"),
    CANNY("边缘检测 Canny", "Canny"),
    OPENPOSE("姿态骨架 OpenPose", "DWPreprocessor")
}

@Serializable
data class ComfyUiControlNetConfig(
    val enabled: Boolean = false,
    val modelName: String = "",
    val strength: Float = 0.65f,
    val startPercent: Float = 0f,
    val endPercent: Float = 0.8f,
    val source: ComfyUiConditionSource = ComfyUiConditionSource.AUTO,
    val preprocessor: ComfyUiControlNetPreprocessor = ComfyUiControlNetPreprocessor.NONE
)

@Serializable
data class ComfyUiIpAdapterConfig(
    val enabled: Boolean = false,
    val weight: Float = 0.7f,
    val maxImages: Int = 3,
    val preset: String = "PLUS (high strength)",
    val startAt: Float = 0f,
    val endAt: Float = 1f,
    /** Split STYLE references from identity/scene/continuity references into independent IPAdapterAdvanced nodes. */
    val splitStyleAndIdentity: Boolean = true,
    val styleWeight: Float = 0.65f,
    val styleWeightType: String = "style transfer",
    val styleStartAt: Float = 0f,
    val styleEndAt: Float = 0.85f,
    val identityWeight: Float = 0.75f,
    val identityWeightType: String = "linear",
    val identityStartAt: Float = 0f,
    val identityEndAt: Float = 1f,
    val combineEmbeds: String = "concat",
    val embedsScaling: String = "V only"
)

@Serializable
data class ComfyUiHiresFixConfig(
    val enabled: Boolean = false,
    val scale: Float = 1.5f,
    val steps: Int = 12,
    val denoise: Float = 0.4f,
    /** Use "Latent (nearest-exact)" for latent upscale, or a pixel upscaler model name (e.g. 4x-AnimeSharp.pth). */
    val upscalerModel: String = "Latent (nearest-exact)"
)

/** 第二路 ControlNet（如 Depth + Lineart / SoftEdge + OpenPose 叠加），增强双人亲密交叠层次。 */
@Serializable
data class ComfyUiSecondaryControlNetConfig(
    val enabled: Boolean = false,
    val modelName: String = "",
    val strength: Float = 0.55f,
    val startPercent: Float = 0f,
    val endPercent: Float = 0.75f,
    val preprocessor: ComfyUiControlNetPreprocessor = ComfyUiControlNetPreprocessor.DEPTH
)

/** 双人分域提示词与独立 Mask IP-Adapter 空间模式。 */
@Serializable
enum class ComfyUiRegionalMode(val label: String) {
    OFF("关闭"),
    LEFT_RIGHT("左右分域对峙"),
    TOP_BOTTOM("上下位压迫")
}

@Serializable
data class ComfyUiRegionalConfig(
    val mode: ComfyUiRegionalMode = ComfyUiRegionalMode.OFF,
    val splitRatio: Float = 0.5f,
    val featherPx: Int = 64,
    val bindPerCharacterIpAdapter: Boolean = true,
    val perCharacterIpWeight: Float = 0.72f
)

/** ComfyUI Impact Pack 自动检测局部精修（FaceDetailer / HandDetailer）。 */
@Serializable
data class ComfyUiDetailerConfig(
    val enabled: Boolean = false,
    val faceEnabled: Boolean = true,
    val faceDetectorModel: String = "bbox/face_yolov8m.pt",
    val faceDenoise: Float = 0.35f,
    val faceSteps: Int = 20,
    val faceGuideSize: Int = 512,
    val handEnabled: Boolean = false,
    val handDetectorModel: String = "bbox/hand_yolov8n.pt",
    val handDenoise: Float = 0.40f,
    val handSteps: Int = 20,
    val handGuideSize: Int = 512,
    val cropFactor: Float = 2.0f,
    val bboxThreshold: Float = 0.5f
)

@Serializable
data class ComfyUiWorkflowOverrides(
    val positiveNodeId: String = "",
    val negativeNodeId: String = "",
    val samplerNodeId: String = "",
    val latentNodeId: String = "",
    val checkpointNodeId: String = "",
    val saveImageNodeId: String = "",
    val controlNetNodeId: String = "",
    val ipAdapterNodeId: String = "",
    val hiresSamplerNodeId: String = ""
)

@Serializable
data class ComfyUiConfig(
    /** API-format ComfyUI workflow JSON (`{ "nodeId": { "class_type": ..., "inputs": ... } }`). Blank uses built-in template. */
    val workflowJson: String = "",
    val workflowName: String = "",
    /** Overrides ImageModelConfig.modelName for CheckpointLoaderSimple when non-blank. */
    val checkpointName: String = "",
    val steps: Int = 24,
    val cfg: Float = 6.5f,
    val samplerName: String = "euler_ancestral",
    val scheduler: String = "karras",
    val seedMode: ComfyUiSeedMode = ComfyUiSeedMode.LOCKED,
    val loras: List<ComfyUiLoraEntry> = emptyList(),
    val controlNet: ComfyUiControlNetConfig = ComfyUiControlNetConfig(),
    val secondaryControlNet: ComfyUiSecondaryControlNetConfig = ComfyUiSecondaryControlNetConfig(),
    val ipAdapter: ComfyUiIpAdapterConfig = ComfyUiIpAdapterConfig(),
    val regional: ComfyUiRegionalConfig = ComfyUiRegionalConfig(),
    val hiresFix: ComfyUiHiresFixConfig = ComfyUiHiresFixConfig(),
    val detailer: ComfyUiDetailerConfig = ComfyUiDetailerConfig(),
    val overrides: ComfyUiWorkflowOverrides = ComfyUiWorkflowOverrides(),
    val pollIntervalMs: Long = 1000L,
    val maxPollAttempts: Int = 180,
    val costPerCallCny: Double = 0.0,
    val referenceBudget: Int = 4
) {
    fun effectiveReferenceBudget(): Int {
        val base = if (ipAdapter.enabled) ipAdapter.maxImages.coerceIn(0, 8) else referenceBudget.coerceIn(0, 8)
        return if (controlNet.enabled || secondaryControlNet.enabled) maxOf(base, 1) else base
    }

    fun sanitizedCostPerCallCny(): Double =
        if (costPerCallCny.isFinite() && costPerCallCny >= 0.0) costPerCallCny else 0.0
}
