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
    val routing = if (projectId != null && ledgerRepository != null) {
        withContext(Dispatchers.IO) {
            ledgerRepository.projectModelRoutingStore.getRouting(projectId)
        }
    } else null
    val slots = ledgerRepository?.preflightAgentSlots()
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
            storyMemorySummary = ep.storyMemorySummary,
            sourceNovelText = ep.sourceNovelText
        )
    }
    val continuityWarningPairs = activeContinuityWarnings.mapNotNull { raw ->
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return@mapNotNull null
        val separatorIdx = trimmed.indexOf('|')
        if (separatorIdx > 0) {
            val target = trimmed.substring(0, separatorIdx).trim().ifBlank { "跨集状态连续性" }
            val detail = trimmed.substring(separatorIdx + 1).trim()
            if (detail.isEmpty()) null else target to detail
        } else {
            val episodeNum = Regex("""第(\d+)集""").find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull()
            val matchedEpisodeId = episodeNum?.let { num ->
                episodeEntities.firstOrNull { it.episodeNumber == num }?.id?.trim()?.takeIf { it.isNotEmpty() }
            }
            val target = matchedEpisodeId ?: episodeNum?.let { "第${it}集" } ?: "跨集状态连续性"
            target to trimmed
        }
    }
    val report = preflightChecker.runPreflightCheck(
        imageConfig = effectiveImage,
        imageHostConfig = imageHostConfig,
        llmConfig = effectiveLlm,
        probeRemote = true,
        project = activeProject,
        episodes = episodeEntities,
        continuityWarnings = continuityWarningPairs,
        shots = activeShots,
        circuitBreakerHealths = ledgerRepository?.getProviderHealthStatuses() ?: providerHealthStatuses,
        agentSlots = slots,
    )
    if (projectId != null && ledgerRepository != null) {
        val current = withContext(Dispatchers.IO) {
            ledgerRepository.projectModelRoutingStore.getRouting(projectId)
        }
        check(current == routing) { "项目路由已更改，请重新体检" }
    }
    check(ledgerRepository?.preflightAgentSlots() == slots) { "模型槽位已更改，请重新体检" }
    return report
}
