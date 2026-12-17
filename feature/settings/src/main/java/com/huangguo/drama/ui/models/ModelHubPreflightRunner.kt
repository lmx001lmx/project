package com.huangguo.drama.ui.models

import com.huangguo.drama.data.DramaRepository
import com.huangguo.drama.data.local.EpisodeEntity
import com.huangguo.drama.data.remote.PreflightReport
import com.huangguo.drama.data.remote.ProductionPreflightChecker
import com.huangguo.drama.data.remote.ProviderHealthStatus
import com.huangguo.drama.domain.model.DramaProject
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.ImageHostConfig
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.LlmModelConfig
import com.huangguo.drama.domain.model.StoryboardShot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun runModelHubPreflight(
    activeProject: DramaProject?,
    activeEpisodes: List<Episode>,
    activeShots: List<StoryboardShot>,
    activeContinuityWarnings: List<String>,
    activeDefaultProviderId: String,
    imageConfig: ImageModelConfig,
    llmConfig: LlmModelConfig,
    imageHostConfig: ImageHostConfig,
    providerHealthStatuses: List<ProviderHealthStatus>,
    ledgerRepository: DramaRepository?,
    preflightChecker: ProductionPreflightChecker
): PreflightReport {

    val projectId = activeProject?.id
    val effectiveImage = projectId?.let { ledgerRepository?.resolveImageConfigForProject(it) } ?: imageConfig
    val effectiveLlm = projectId?.let { ledgerRepository?.resolveLlmConfigForProject(it) } ?: llmConfig
    val episodeEntities = activeEpisodes.map { ep ->
        EpisodeEntity(
            id = ep.id,
            projectId = ep.projectId,
            episodeNumber = ep.episodeNumber,
            title = ep.title,
            synopsis = ep.synopsis,
            hookEnding = ep.hookEnding,
            exportedComicPath = ep.exportedComicPath,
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
    val routing = if (projectId != null && ledgerRepository != null) {
        withContext(Dispatchers.IO) {
            ledgerRepository.projectModelRoutingStore.getRouting(projectId)
        }
    } else null
    val report = preflightChecker.runPreflightCheck(
        imageConfig = effectiveImage,
        imageHostConfig = imageHostConfig,
        llmConfig = effectiveLlm,
        probeRemote = true,
        project = activeProject,
        episodes = episodeEntities,
        continuityWarnings = continuityWarningPairs,
        shots = activeShots,
        circuitBreakerHealths = providerHealthStatuses,
    )
    if (projectId != null && ledgerRepository != null) {
        val current = withContext(Dispatchers.IO) {
            ledgerRepository.projectModelRoutingStore.getRouting(projectId)
        }
        check(current == routing) { "项目路由已更改，请重新体检" }
    }
    return report
}
