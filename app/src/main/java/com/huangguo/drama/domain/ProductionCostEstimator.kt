package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoProviderType
import java.util.Locale
import kotlin.math.round

data class ProductionCostEstimate(
    val episodeCount: Int,
    val shotCount: Int,
    val pendingVideoShots: Int,
    val totalVideoSeconds: Int,
    val estimatedImageCalls: Int,
    val estimatedTtsChars: Int,
    val estimatedLipSyncShots: Int,
    val estimatedDurationSeconds: Int,
    val estimatedCostCny: Double,
    val providerLabel: String,
    val breakdown: List<String>
)

object ProductionCostEstimator {

    private val LIP_SYNC_ELIGIBLE_SCALES = setOf(
        ShotScale.ECU,
        ShotScale.CU,
        ShotScale.MS
    )

    fun estimateEpisode(
        shots: List<StoryboardShot>,
        videoProvider: VideoProviderType,
        imageProvider: ImageProviderType,
        ttsProvider: TtsProviderType,
        lipSyncProvider: LipSyncProviderType,
        includeLipSync: Boolean = true
    ): ProductionCostEstimate {
        return estimateInternal(
            episodeCount = 1,
            shots = shots,
            videoProvider = videoProvider,
            imageProvider = imageProvider,
            ttsProvider = ttsProvider,
            lipSyncProvider = lipSyncProvider,
            includeLipSync = includeLipSync
        )
    }

    fun estimateProject(
        episodeShots: Map<String, List<StoryboardShot>>,
        videoProvider: VideoProviderType,
        imageProvider: ImageProviderType,
        ttsProvider: TtsProviderType,
        lipSyncProvider: LipSyncProviderType,
        includeLipSync: Boolean = true
    ): ProductionCostEstimate {
        val allShots = episodeShots.values.flatten()
        return estimateInternal(
            episodeCount = episodeShots.size,
            shots = allShots,
            videoProvider = videoProvider,
            imageProvider = imageProvider,
            ttsProvider = ttsProvider,
            lipSyncProvider = lipSyncProvider,
            includeLipSync = includeLipSync
        )
    }

    private fun estimateInternal(
        episodeCount: Int,
        shots: List<StoryboardShot>,
        videoProvider: VideoProviderType,
        imageProvider: ImageProviderType,
        ttsProvider: TtsProviderType,
        lipSyncProvider: LipSyncProviderType,
        includeLipSync: Boolean
    ): ProductionCostEstimate {
        val providerLabel = videoProvider.shortBadge
        if (shots.isEmpty()) {
            return ProductionCostEstimate(
                episodeCount = episodeCount,
                shotCount = 0,
                pendingVideoShots = 0,
                totalVideoSeconds = 0,
                estimatedImageCalls = 0,
                estimatedTtsChars = 0,
                estimatedLipSyncShots = 0,
                estimatedDurationSeconds = 0,
                estimatedCostCny = 0.0,
                providerLabel = providerLabel,
                breakdown = listOf("暂无分镜，预计费用 ¥0.00，预计耗时 0 秒")
            )
        }

        val pendingShots = shots.filter {
            it.status != ShotStatus.COMPLETED || it.localVideoPath.isBlank()
        }
        val pendingVideoShots = pendingShots.size
        val totalVideoSeconds = pendingShots.sumOf { it.durationSeconds.coerceAtLeast(1) }

        val estimatedImageCalls = pendingShots.count {
            it.firstFrameUrl.isBlank() && it.keyframeLocalPath.isBlank()
        }

        val pendingAudioShots = shots.filter {
            it.dialogue.isNotBlank() && it.localAudioPath.isBlank()
        }
        val estimatedTtsChars = pendingAudioShots.sumOf { it.dialogue.trim().length }

        val lipSyncActive = includeLipSync && lipSyncProvider != LipSyncProviderType.DISABLED
        val estimatedLipSyncShots = if (lipSyncActive) {
            shots.count {
                it.dialogue.isNotBlank() &&
                    it.scale in LIP_SYNC_ELIGIBLE_SCALES &&
                    it.lipSyncedVideoPath.isBlank()
            }
        } else {
            0
        }

        val videoCost = totalVideoSeconds * videoPricePerSecondCny(videoProvider)
        val imageCost = estimatedImageCalls * imagePricePerCallCny(imageProvider)
        val ttsCost = (estimatedTtsChars / 1000.0) * ttsPricePerThousandCharsCny(ttsProvider)
        val lipSyncCost = estimatedLipSyncShots * lipSyncPricePerShotCny(lipSyncProvider)
        val totalCost = roundToCents(videoCost + imageCost + ttsCost + lipSyncCost)

        val videoDurationSec = pendingVideoShots * videoEtaSecondsPerShot(videoProvider)
        val imageDurationSec = estimatedImageCalls * imageEtaSecondsPerCall(imageProvider)
        val ttsDurationSec = pendingAudioShots.size * ttsEtaSecondsPerShot(ttsProvider)
        val lipSyncDurationSec = estimatedLipSyncShots * lipSyncEtaSecondsPerShot(lipSyncProvider)
        val estimatedDurationSeconds = videoDurationSec + imageDurationSec + ttsDurationSec + lipSyncDurationSec

        val breakdown = buildList {
            add(
                "视频生成（${videoProvider.shortBadge}）：待生成 $pendingVideoShots/${shots.size} 镜" +
                    "（${totalVideoSeconds}秒），预计 ¥${formatCny(videoCost)}"
            )
            add(
                "关键帧生成（${imageProvider.displayName}）：待生图 $estimatedImageCalls 次，" +
                    "预计 ¥${formatCny(imageCost)}"
            )
            add(
                "配音合成（${ttsProvider.displayName}）：待配音 $estimatedTtsChars 字，" +
                    "预计 ¥${formatCny(ttsCost)}"
            )
            if (lipSyncActive) {
                add(
                    "对口型渲染（${lipSyncProvider.displayName}）：近景/特写 $estimatedLipSyncShots 镜，" +
                        "预计 ¥${formatCny(lipSyncCost)}"
                )
            } else {
                add("对口型渲染：未启用（¥0.00）")
            }
            add(
                "合计（${episodeCount}集 / ${shots.size}镜）：预计费用 ¥${formatCny(totalCost)}，" +
                    "预计耗时 ${formatDuration(estimatedDurationSeconds)}"
            )
        }

        return ProductionCostEstimate(
            episodeCount = episodeCount,
            shotCount = shots.size,
            pendingVideoShots = pendingVideoShots,
            totalVideoSeconds = totalVideoSeconds,
            estimatedImageCalls = estimatedImageCalls,
            estimatedTtsChars = estimatedTtsChars,
            estimatedLipSyncShots = estimatedLipSyncShots,
            estimatedDurationSeconds = estimatedDurationSeconds,
            estimatedCostCny = totalCost,
            providerLabel = providerLabel,
            breakdown = breakdown
        )
    }

    private fun videoPricePerSecondCny(provider: VideoProviderType): Double = when (provider) {
        VideoProviderType.LOCAL_DEMO -> 0.0
        VideoProviderType.WANX -> 0.24
        VideoProviderType.CUSTOM_REST -> 0.30
        VideoProviderType.SEEDANCE -> 0.36
        VideoProviderType.HAILUO -> 0.40
        VideoProviderType.KLING -> 0.48
        VideoProviderType.RUNWAY -> 0.56
    }

    private fun imagePricePerCallCny(provider: ImageProviderType): Double = when (provider) {
        ImageProviderType.LOCAL_KEYFRAME -> 0.0
        ImageProviderType.DASHSCOPE_WANX_IMG -> 0.12
        ImageProviderType.OPENAI_COMPAT -> 0.15
    }

    private fun ttsPricePerThousandCharsCny(provider: TtsProviderType): Double = when (provider) {
        TtsProviderType.LOCAL_SYNTH_TTS -> 0.0
        TtsProviderType.DASHSCOPE_COSYVOICE -> 0.10
        TtsProviderType.OPENAI_COMPAT_TTS -> 0.12
        TtsProviderType.FISH_SPEECH -> 0.15
        TtsProviderType.MINIMAX_TTS -> 0.18
    }

    private fun lipSyncPricePerShotCny(provider: LipSyncProviderType): Double = when (provider) {
        LipSyncProviderType.DISABLED -> 0.0
        LipSyncProviderType.MUSETALK_COMPAT -> 0.15
        LipSyncProviderType.FAL_LATENTSYNC -> 0.65
        LipSyncProviderType.KLING_LIPSYNC -> 0.80
    }

    private fun videoEtaSecondsPerShot(provider: VideoProviderType): Int = when (provider) {
        VideoProviderType.LOCAL_DEMO -> 4
        VideoProviderType.WANX, VideoProviderType.SEEDANCE -> 45
        VideoProviderType.HAILUO,
        VideoProviderType.KLING,
        VideoProviderType.RUNWAY,
        VideoProviderType.CUSTOM_REST -> 60
    }

    private fun imageEtaSecondsPerCall(provider: ImageProviderType): Int = when (provider) {
        ImageProviderType.LOCAL_KEYFRAME -> 1
        ImageProviderType.OPENAI_COMPAT,
        ImageProviderType.DASHSCOPE_WANX_IMG -> 8
    }

    private fun ttsEtaSecondsPerShot(provider: TtsProviderType): Int = when (provider) {
        TtsProviderType.LOCAL_SYNTH_TTS -> 1
        TtsProviderType.OPENAI_COMPAT_TTS,
        TtsProviderType.FISH_SPEECH,
        TtsProviderType.MINIMAX_TTS,
        TtsProviderType.DASHSCOPE_COSYVOICE -> 3
    }

    private fun lipSyncEtaSecondsPerShot(provider: LipSyncProviderType): Int = when (provider) {
        LipSyncProviderType.DISABLED -> 0
        LipSyncProviderType.MUSETALK_COMPAT -> 25
        LipSyncProviderType.KLING_LIPSYNC,
        LipSyncProviderType.FAL_LATENTSYNC -> 40
    }

    private fun roundToCents(amount: Double): Double = round(amount * 100.0) / 100.0

    private fun formatCny(amount: Double): String = String.format(Locale.US, "%.2f", amount)

    private fun formatDuration(totalSeconds: Int): String {
        if (totalSeconds <= 0) return "0 秒"
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        return when {
            minutes == 0 -> "${seconds} 秒"
            seconds == 0 -> "${minutes} 分钟"
            else -> "${minutes} 分 ${seconds} 秒"
        }
    }
}
