package com.huangguo.drama.domain

import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.ImageProviderType
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LipSyncProviderType
import com.huangguo.drama.domain.model.ShotScale
import com.huangguo.drama.domain.model.ShotStatus
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.TtsProviderType
import com.huangguo.drama.domain.model.VideoModelConfig
import com.huangguo.drama.domain.model.VideoProviderType
import java.util.Locale
import kotlin.math.round

internal fun StoryboardShot.hasPendingRemoteTask(): Boolean =
    providerId != VideoProviderType.LOCAL_DEMO.id && remoteTaskId.isNotBlank() &&
        (status == ShotStatus.POLLING || status == ShotStatus.DOWNLOADING)

internal fun StoryboardShot.hasReadableVoiceover(): Boolean = localAudioPath.isNotBlank() && try {
    java.io.File(localAudioPath).let { it.isFile && it.canRead() && it.length() > 0L }
} catch (_: SecurityException) {
    false
}

internal fun StoryboardShot.needsVoiceover(): Boolean =
    (narration.isNotBlank() || dialogue.isNotBlank()) && !hasReadableVoiceover()

/** Pending jobs retain their original duration. A longer voice track invalidates a finished clip. */
internal fun StoryboardShot.alignedForVoiceover(): StoryboardShot {
    if (audioDurationMs <= 0L || hasPendingRemoteTask()) return this
    val seconds = kotlin.math.ceil(audioDurationMs / 1000.0).toInt().coerceIn(5, 15)
    if (seconds <= durationSeconds) return this
    return copy(durationSeconds = seconds, status = ShotStatus.DRAFT, localVideoPath = "", lipSyncedVideoPath = "")
}

internal fun StoryboardShot.needsDialogueLipSync(): Boolean =
    dialogue.isNotBlank() && narration.isBlank() && lipSyncedVideoPath.isBlank() &&
        (scale == ShotScale.ECU || scale == ShotScale.CU || scale == ShotScale.MS)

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

    private const val DEFAULT_ESTIMATED_NARRATION_CHARS_PER_SHOT = 24
    private const val DEFAULT_ESTIMATED_DIALOGUE_CHARS_PER_SHOT = 16

    fun estimateEpisode(
        shots: List<StoryboardShot>,
        videoProvider: VideoProviderType,
        imageProvider: ImageProviderType,
        ttsProvider: TtsProviderType,
        lipSyncProvider: LipSyncProviderType,
        includeLipSync: Boolean = true,
        providerByShotId: Map<String, VideoProviderType> = emptyMap(),
        lockedShotIds: Set<String> = emptySet()
    ): ProductionCostEstimate {
        return estimateInternal(
            episodeCount = 1,
            shots = shots,
            videoProvider = videoProvider,
            imageProvider = imageProvider,
            ttsProvider = ttsProvider,
            lipSyncProvider = lipSyncProvider,
            includeLipSync = includeLipSync,
            providerByShotId = providerByShotId,
            lockedShotIds = lockedShotIds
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

    fun estimateBookRemainingCost(
        project: DramaProject,
        episodes: List<Episode>,
        existingShots: List<StoryboardShot>,
        targetShotsPerUnadaptedChapter: Int = 8,
        videoConfig: VideoModelConfig,
        imageConfig: ImageModelConfig,
        ttsConfig: TtsModelConfig,
        lipSyncConfig: LipSyncModelConfig,
        providerByShotId: Map<String, VideoProviderType> = emptyMap(),
        includeLipSync: Boolean = false,
        lockedShotIds: Set<String> = emptySet()
    ): ProductionCostEstimate {
        val projectEpisodes = episodes.filter { it.projectId == project.id }
        val shotsByEpisode = existingShots.filter { it.projectId == project.id }.groupBy { it.episodeId }
        val remainingEpisodes = projectEpisodes.filter { episode ->
            val shots = shotsByEpisode[episode.id].orEmpty()
            val output = java.io.File(episode.exportedVideoPath)
            !output.isFile || !output.canRead() || output.length() <= 0L ||
                shots.any { shot ->
                    shot.updatedAt > episode.exportedAt || shot.needsVoiceover() ||
                        itPendingVideo(shot.status, shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }) ||
                        (shot.id !in lockedShotIds && (shot.alignedForVoiceover() !== shot ||
                            (includeLipSync && lipSyncConfig.providerType != LipSyncProviderType.DISABLED && shot.needsDialogueLipSync())))
                }
        }
        val providerLabel = videoConfig.providerType.shortBadge

        if (remainingEpisodes.isEmpty()) {
            return ProductionCostEstimate(
                episodeCount = 0,
                shotCount = 0,
                pendingVideoShots = 0,
                totalVideoSeconds = 0,
                estimatedImageCalls = 0,
                estimatedTtsChars = 0,
                estimatedLipSyncShots = 0,
                estimatedDurationSeconds = 0,
                estimatedCostCny = 0.0,
                providerLabel = providerLabel,
                breakdown = listOf("全书 ${projectEpisodes.size} 章均已成片，剩余预计费用 ¥0.00，预计耗时 0 秒")
            )
        }

        val safeTargetShots = targetShotsPerUnadaptedChapter.coerceAtLeast(1)
        val shotDuration = videoConfig.defaultDuration.coerceAtLeast(1)
        val combinedShots = mutableListOf<StoryboardShot>()
        var unadaptedChapterCount = 0

        for (episode in remainingEpisodes) {
            val epShots = shotsByEpisode[episode.id].orEmpty()
            if (epShots.isNotEmpty()) {
                combinedShots.addAll(epShots)
            } else {
                unadaptedChapterCount++
                val sourceChars = episode.sourceNovelText.count { !it.isWhitespace() }
                val totalEstimatedChars = if (sourceChars > 0) {
                    sourceChars
                } else {
                    safeTargetShots * (DEFAULT_ESTIMATED_NARRATION_CHARS_PER_SHOT + DEFAULT_ESTIMATED_DIALOGUE_CHARS_PER_SHOT)
                }
                val perShotChars = (totalEstimatedChars / safeTargetShots).coerceAtLeast(1)
                val remainderChars = totalEstimatedChars % safeTargetShots

                for (idx in 1..safeTargetShots) {
                    val shotChars = perShotChars + if (idx <= remainderChars) 1 else 0
                    val isDialogueShot = idx % 2 == 1
                    val dialogueLen = if (isDialogueShot) shotChars else 0
                    val narrationLen = (shotChars - dialogueLen).coerceAtLeast(0)
                    combinedShots.add(
                        StoryboardShot(
                            id = "est_${episode.id}_$idx",
                            episodeId = episode.id,
                            projectId = project.id,
                            shotIndex = idx,
                            scale = if (isDialogueShot) ShotScale.CU else ShotScale.WS,
                            visualPrompt = "待拆镜章节预估镜头 #$idx",
                            dialogue = "字".repeat(dialogueLen),
                            narration = "旁".repeat(narrationLen),
                            durationSeconds = shotDuration,
                            providerId = videoConfig.providerType.id,
                            status = ShotStatus.DRAFT
                        )
                    )
                }
            }
        }

        val baseEstimate = estimateInternal(
            episodeCount = remainingEpisodes.size,
            shots = combinedShots,
            videoProvider = videoConfig.providerType,
            imageProvider = imageConfig.providerType,
            ttsProvider = ttsConfig.providerType,
            lipSyncProvider = lipSyncConfig.providerType,
            includeLipSync = includeLipSync,
            providerByShotId = providerByShotId,
            lockedShotIds = lockedShotIds
        )

        val bookHeader = "全书剩余进度：未成片 ${remainingEpisodes.size}/${projectEpisodes.size} 章" +
            "（其中待拆镜 $unadaptedChapterCount 章，按每章 $safeTargetShots 镜、约半数为对白近景估算）"
        return baseEstimate.copy(
            breakdown = listOf(bookHeader) + baseEstimate.breakdown
        )
    }

    private fun estimateInternal(
        episodeCount: Int,
        shots: List<StoryboardShot>,
        videoProvider: VideoProviderType,
        imageProvider: ImageProviderType,
        ttsProvider: TtsProviderType,
        lipSyncProvider: LipSyncProviderType,
        includeLipSync: Boolean,
        providerByShotId: Map<String, VideoProviderType> = emptyMap(),
        lockedShotIds: Set<String> = emptySet()
    ): ProductionCostEstimate {
        fun route(shot: StoryboardShot) = providerByShotId[shot.id] ?: videoProvider
        val providerLabel = shots.map { route(it).shortBadge }.distinct().joinToString(" / ").ifBlank { videoProvider.shortBadge }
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

        val editable = shots.filterNot { it.id in lockedShotIds }.map { it.alignedForVoiceover() }
        val pendingShots = editable.filter { shot ->
            val path = shot.lipSyncedVideoPath.ifBlank { shot.localVideoPath }.trim()
            itPendingVideo(shot.status, path)
        }
        val pendingVideoShots = pendingShots.size
        val totalVideoSeconds = pendingShots.sumOf { billableVideoSeconds(route(it), it.durationSeconds) }

        // Polling/downloading still takes time, but the submission was already billed.
        val newSubmissions = pendingShots.filterNot { it.hasPendingRemoteTask() }
        val estimatedImageCalls = newSubmissions.count {
            it.firstFrameUrl.isBlank() && it.keyframeLocalPath.isBlank()
        }

        val pendingAudioShots = editable.filter { it.needsVoiceover() }
        val estimatedTtsChars = pendingAudioShots.sumOf { shot ->
            shot.narration.trim().length + shot.dialogue.trim().length
        }

        val lipSyncActive = includeLipSync && lipSyncProvider != LipSyncProviderType.DISABLED
        val estimatedLipSyncShots = if (lipSyncActive) {
            editable.count { it.needsDialogueLipSync() || (it.needsVoiceover() && it.copy(lipSyncedVideoPath = "").needsDialogueLipSync()) }
        } else {
            0
        }

        val videoCost = newSubmissions.sumOf { shot ->
            val provider = route(shot)
            billableVideoSeconds(provider, shot.durationSeconds) * videoPricePerSecondCny(provider)
        }
        val imageCost = estimatedImageCalls * imagePricePerCallCny(imageProvider)
        val ttsCost = (estimatedTtsChars / 1000.0) * ttsPricePerThousandCharsCny(ttsProvider)
        val lipSyncCost = estimatedLipSyncShots * lipSyncPricePerShotCny(lipSyncProvider)
        val totalCost = roundToCents(videoCost + imageCost + ttsCost + lipSyncCost)

        val videoDurationSec = pendingShots.sumOf { videoEtaSecondsPerShot(route(it)) }
        val imageDurationSec = estimatedImageCalls * imageEtaSecondsPerCall(imageProvider)
        val ttsDurationSec = pendingAudioShots.size * ttsEtaSecondsPerShot(ttsProvider)
        val lipSyncDurationSec = estimatedLipSyncShots * lipSyncEtaSecondsPerShot(lipSyncProvider)
        val estimatedDurationSeconds = videoDurationSec + imageDurationSec + ttsDurationSec + lipSyncDurationSec

        val breakdown = buildList {
            if (editable.size < shots.size) add("已锁定 ${shots.size - editable.size} 镜，缺失素材须解锁后补做")
            add(
                "视频生成（$providerLabel）：待生成 $pendingVideoShots/${shots.size} 镜" +
                    "（${totalVideoSeconds}秒），预计 ¥${formatCny(videoCost)}"
            )
            add(
                "关键帧生成（${imageProvider.displayName}）：待生图 $estimatedImageCalls 次，" +
                    "预计 ¥${formatCny(imageCost)}"
            )
            add(
                "配音合成（${ttsProvider.displayName}）：待配音 ${pendingAudioShots.size} 镜 / $estimatedTtsChars 字（含旁白与对白），" +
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

    /** Matches the duration tier sent by each built in adapter, for estimates and approvals. */
    fun billableVideoSeconds(provider: VideoProviderType, requestedSeconds: Int): Int = when (provider) {
        VideoProviderType.LOCAL_DEMO -> requestedSeconds.coerceIn(3, 8)
        VideoProviderType.WANX,
        VideoProviderType.KLING,
        VideoProviderType.RUNWAY -> if (requestedSeconds > 5) 10 else 5
        VideoProviderType.HAILUO -> if (requestedSeconds > 6) 10 else 6
        VideoProviderType.SEEDANCE -> requestedSeconds.coerceIn(4, 10)
        VideoProviderType.CUSTOM_REST -> requestedSeconds.coerceAtLeast(1)
    }

    private fun itPendingVideo(status: ShotStatus, path: String): Boolean =
        status != ShotStatus.COMPLETED || path.isBlank() || runCatching {
            val file = java.io.File(path)
            !file.isFile || file.length() <= 0L
        }.getOrDefault(true)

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
