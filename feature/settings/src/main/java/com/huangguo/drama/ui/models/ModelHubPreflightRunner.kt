package com.huangguo.drama.ui.models

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.AudioHostConfig
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LipSyncModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import com.huangguo.drama.domain.model.TtsModelConfig
import com.huangguo.drama.domain.model.VideoModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun runModelHubPreflight(
    activeProject: DramaProject?,
    activeEpisodes: List<Episode>,
    activeShots: List<StoryboardShot>,
    activeContinuityWarnings: List<String>,
    videoConfigs: List<VideoModelConfig>,
    activeDefaultProviderId: String,
    imageConfig: ImageModelConfig,
    llmConfig: LlmModelConfig,
    ttsConfig: TtsModelConfig,
    lipSyncConfig: LipSyncModelConfig,
    imageHostConfig: ImageHostConfig,
    audioHostConfig: AudioHostConfig,
    providerHealthStatuses: List<ProviderHealthStatus>,
    ledgerRepository: DramaRepository?,
    preflightChecker: ProductionPreflightChecker
): PreflightReport {
    val routing = withContext(Dispatchers.IO) {
        activeProject?.let { ledgerRepository?.projectModelRoutingStore?.getRouting(it.id) }
    }
    val provider = routing?.videoProviderId.orEmpty().trim()
        .ifBlank { activeShots.firstOrNull()?.providerId.orEmpty() }
        .ifBlank { activeProject?.defaultProviderId.orEmpty() }
        .ifBlank { activeDefaultProviderId }
    val base = videoConfigs.firstOrNull { it.providerType.id == provider }
        ?: error("未找到项目视频服务配置：$provider")
    val primaryVideo = base.copy(
        modelName = routing?.videoModelName.orEmpty().trim().ifBlank { base.modelName },
        defaultResolution = routing?.videoResolution.orEmpty().trim().ifBlank { base.defaultResolution }
    )
    val backups = videoConfigs.filter {
        it.providerType.id != primaryVideo.providerType.id
    }
    val projectId = activeProject?.id
    val effectiveImage = projectId?.let { ledgerRepository?.resolveImageConfigForProject(it) } ?: imageConfig
    val effectiveLlm = projectId?.let { ledgerRepository?.resolveLlmConfigForProject(it) } ?: llmConfig
    val effectiveTts = projectId?.let { ledgerRepository?.resolveTtsConfigForProject(it) } ?: ttsConfig
    val effectiveLipSync = projectId?.let { ledgerRepository?.resolveLipSyncConfigForProject(it) } ?: lipSyncConfig
    val episodeEntities = activeEpisodes.map { ep ->
        EpisodeEntity(
            id = ep.id,
            projectId = ep.projectId,
            episodeNumber = ep.episodeNumber,
            title = ep.title,
            synopsis = ep.synopsis,
            hookEnding = ep.hookEnding,
            exportedVideoPath = ep.exportedVideoPath,
            exportedAt = ep.exportedAt,
            bgmStyle = ep.bgmStyle,
            burnSubtitles = ep.burnSubtitles,
            storyMemorySummary = ep.storyMemorySummary,
            subtitleStyleId = ep.subtitleStyleId,
            sourceNovelText = ep.sourceNovelText
        )
    }
    val continuityWarningPairs = activeContinuityWarnings.mapNotNull { raw ->
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) null else "" to trimmed
    }
    val report = preflightChecker.runPreflightCheck(
        videoConfig = primaryVideo,
        backupVideoConfigs = backups,
        imageConfig = effectiveImage,
        ttsConfig = effectiveTts,
        lipSyncConfig = effectiveLipSync,
        imageHostConfig = imageHostConfig,
        llmConfig = effectiveLlm,
        probeRemote = true,
        project = activeProject,
        episodes = episodeEntities,
        continuityWarnings = continuityWarningPairs,
        shots = activeShots,
        circuitBreakerHealths = providerHealthStatuses,
        audioHostConfig = audioHostConfig
    )
    if (projectId != null && ledgerRepository != null) {
        val current = withContext(Dispatchers.IO) {
            ledgerRepository.projectModelRoutingStore.getRouting(projectId)
        }
        check(current == routing) { "项目路由已更改，请重新体检" }
    }
    return report
}
