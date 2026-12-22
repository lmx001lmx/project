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
data class ComfyUiControlNetConfig(
    val enabled: Boolean = false,
    val modelName: String = "",
    val strength: Float = 0.65f,
    val startPercent: Float = 0f,
    val endPercent: Float = 0.8f,
    val source: ComfyUiConditionSource = ComfyUiConditionSource.AUTO
)

@Serializable
data class ComfyUiIpAdapterConfig(
    val enabled: Boolean = false,
    val weight: Float = 0.7f,
    val maxImages: Int = 3,
    val preset: String = "PLUS (high strength)",
    val startAt: Float = 0f,
    val endAt: Float = 1f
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
    val ipAdapter: ComfyUiIpAdapterConfig = ComfyUiIpAdapterConfig(),
    val hiresFix: ComfyUiHiresFixConfig = ComfyUiHiresFixConfig(),
    val overrides: ComfyUiWorkflowOverrides = ComfyUiWorkflowOverrides(),
    val pollIntervalMs: Long = 1000L,
    val maxPollAttempts: Int = 180,
    val costPerCallCny: Double = 0.0,
    val referenceBudget: Int = 4
) {
    fun effectiveReferenceBudget(): Int {
        val base = if (ipAdapter.enabled) ipAdapter.maxImages.coerceIn(0, 8) else referenceBudget.coerceIn(0, 8)
        return if (controlNet.enabled) maxOf(base, 1) else base
    }

    fun sanitizedCostPerCallCny(): Double =
        if (costPerCallCny.isFinite() && costPerCallCny >= 0.0) costPerCallCny else 0.0
}
