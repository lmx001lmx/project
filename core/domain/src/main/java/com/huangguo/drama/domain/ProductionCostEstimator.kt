package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import kotlin.math.ceil

fun StoryboardShot.hasPendingRemoteTask(): Boolean =
    providerId != ImageProviderType.LOCAL_KEYFRAME.id && remoteTaskId.isNotBlank() &&
        status in setOf(ShotStatus.QUEUED, ShotStatus.SUBMITTING, ShotStatus.POLLING, ShotStatus.DOWNLOADING)

data class ProductionCostEstimate(
    val totalShots: Int,
    val pendingPanelShots: Int,
    val estimatedImageCalls: Int,
    val imageCostCny: Double,
    val totalCostCny: Double,
    val estimatedSeconds: Int,
    val remainingEpisodes: Int = 1,
    val summary: String = ""
) {
    val estimatedCostCny: Double get() = totalCostCny
}

data class ComicProductionStats(
    val chapters: Int,
    val storyboarded: Int,
    val panels: Int,
    val ready: Int,
    val failed: Int,
    val candidates: Int,
    val exported: Int,
    val remaining: Int,
    val imageCalls: Int,
    val costCny: Double
)

object ProductionCostEstimator {
    fun estimateComic(stats: ComicProductionStats, config: ImageModelConfig) = ProductionCostEstimate(
        totalShots = stats.panels,
        pendingPanelShots = (stats.panels - stats.ready).coerceAtLeast(0),
        estimatedImageCalls = stats.imageCalls,
        imageCostCny = stats.imageCalls * imagePricePerCallCny(config),
        totalCostCny = stats.costCny,
        estimatedSeconds = stats.imageCalls * imageEtaSecondsPerCall(config),
        remainingEpisodes = stats.remaining,
        summary = "主版本 ${stats.chapters} 话 · 已完成 ${stats.ready}/${stats.panels} 格 · 候选图 ${stats.candidates} 张 · 预估含质检与重绘"
    )


    fun estimateEpisode(
        shots: List<StoryboardShot>,
        imageProvider: ImageProviderType = ImageProviderType.LOCAL_KEYFRAME,
        lockedShotIds: Set<String> = emptySet()
    ): ProductionCostEstimate = estimateInternal(shots, imageProvider, lockedShotIds, remainingEpisodes = 1)

    fun estimateProject(
        episodes: List<Episode>,
        shotsByEpisode: Map<String, List<StoryboardShot>>,
        imageProvider: ImageProviderType = ImageProviderType.LOCAL_KEYFRAME,
        lockedShotIds: Set<String> = emptySet()
    ): ProductionCostEstimate {
        val remainingEps = episodes.count { ep ->
            val exported = ep.exportedComicPath.isNotBlank() && java.io.File(ep.exportedComicPath).let { it.isFile && it.length() > 0L }
            !exported
        }
        val allShots = episodes.flatMap { shotsByEpisode[it.id].orEmpty() }
        return estimateInternal(allShots, imageProvider, lockedShotIds, remainingEpisodes = remainingEps)
    }

    fun estimateBookRemainingCost(
        episodes: List<Episode>,
        shotsByEpisode: Map<String, List<StoryboardShot>>,
        imageConfig: ImageModelConfig,
        lockedShotIds: Set<String> = emptySet(),
        shotImages: Map<String, ImageModelConfig> = emptyMap()
    ): ProductionCostEstimate {
        val remainingEps = episodes.count { ep ->
            val exported = ep.exportedComicPath.isNotBlank() && java.io.File(ep.exportedComicPath).let { it.isFile && it.length() > 0L }
            !exported
        }
        val allShots = episodes.flatMap { shotsByEpisode[it.id].orEmpty() }
        val effectiveProvider = if (!imageConfig.isReadyForRemote()) ImageProviderType.LOCAL_KEYFRAME else imageConfig.providerType
        return estimateInternal(
            shots = allShots,
            imageProvider = effectiveProvider,
            lockedShotIds = lockedShotIds,
            remainingEpisodes = remainingEps,
            imageConfig = imageConfig,
            shotImages = shotImages
        )
    }

    fun needsImage(shot: StoryboardShot): Boolean {
        val path = shot.keyframeLocalPath.trim()
        return shot.status != ShotStatus.COMPLETED || path.isBlank() || !java.io.File(path).let { it.isFile && it.length() > 0L }
    }

    private fun estimateInternal(
        shots: List<StoryboardShot>,
        imageProvider: ImageProviderType,
        lockedShotIds: Set<String>,
        remainingEpisodes: Int,
        imageConfig: ImageModelConfig? = null,
        shotImages: Map<String, ImageModelConfig> = emptyMap()
    ): ProductionCostEstimate {
        val pendingPanels = shots.filter { it.id !in lockedShotIds && needsImage(it) }
        val imageCalls = pendingPanels.size
        val defaultPrice = imageConfig?.let(::imagePricePerCallCny) ?: imagePricePerCallCny(imageProvider)
        val defaultEta = imageConfig?.let(::imageEtaSecondsPerCall) ?: imageEtaSecondsPerCall(imageProvider)
        val imageCost = if (shotImages.isEmpty()) imageCalls * defaultPrice else pendingPanels.sumOf {
            shotImages[it.id]?.let(::imagePricePerCallCny) ?: defaultPrice
        }
        val etaSec = pendingPanels.sumOf { shotImages[it.id]?.let(::imageEtaSecondsPerCall) ?: defaultEta }
        val minutes = if (imageCalls == 0) 0 else ceil(etaSec / 60.0).toInt().coerceAtLeast(1)
        val summary = "待绘 $imageCalls 格 · 预估 ¥${"%.2f".format(imageCost)} · 约 $minutes 分钟"
        return ProductionCostEstimate(
            totalShots = shots.size,
            pendingPanelShots = pendingPanels.size,
            estimatedImageCalls = imageCalls,
            imageCostCny = imageCost,
            totalCostCny = imageCost,
            estimatedSeconds = etaSec,
            remainingEpisodes = remainingEpisodes,
            summary = summary
        )
    }

    fun imagePricePerCallCny(config: ImageModelConfig): Double = when {
        config.providerType == ImageProviderType.LOCAL_KEYFRAME -> 0.0
        config.providerType == ImageProviderType.COMFYUI ->
            if (config.isReadyForRemote()) config.comfyUi.sanitizedCostPerCallCny() else 0.0
        config.apiKey.isBlank() -> 0.0
        config.providerType == ImageProviderType.OPENAI_COMPAT -> when (config.modelFamily) {
            com.huangguo.drama.domain.model.ImageModelFamily.GPT_IMAGE_26_SUNBURST -> 0.24
            com.huangguo.drama.domain.model.ImageModelFamily.AGNES_IMAGE_25_FLASH -> 0.06
            com.huangguo.drama.domain.model.ImageModelFamily.AUTO -> {
                val m = config.modelName.trim().lowercase()
                when {
                    m.contains("sunburst") -> 0.24
                    m.contains("agnes-image") || m.contains("flash") -> 0.06
                    else -> imagePricePerCallCny(config.providerType)
                }
            }
        }
        else -> imagePricePerCallCny(config.providerType)
    }

    fun imagePricePerCallCny(provider: ImageProviderType): Double = when (provider) {
        ImageProviderType.LOCAL_KEYFRAME -> 0.0
        ImageProviderType.COMFYUI -> 0.0
        ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
        ImageProviderType.OPENAI_COMPAT -> 0.15
    }

    fun imageEtaSecondsPerCall(config: ImageModelConfig): Int = when {
        config.providerType == ImageProviderType.LOCAL_KEYFRAME || !config.isReadyForRemote() ->
            imageEtaSecondsPerCall(ImageProviderType.LOCAL_KEYFRAME)
        else -> imageEtaSecondsPerCall(config.providerType)
    }

    fun imageEtaSecondsPerCall(provider: ImageProviderType): Int = when (provider) {
        ImageProviderType.LOCAL_KEYFRAME -> 1
        ImageProviderType.COMFYUI -> 18
        ImageProviderType.DASHSCOPE_WANX_IMG -> 12
        ImageProviderType.OPENAI_COMPAT -> 10
    }
}
