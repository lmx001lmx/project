package com.huangguo.drama.data

import com.huangguo.drama.agent.AgentModelSlot
import com.huangguo.drama.comic.ComicGenerationPipeline
import com.huangguo.drama.comic.ComicPanelStatus
import com.huangguo.drama.comic.ComicQualityStatus
import com.huangguo.drama.comic.isProductionReady
import com.huangguo.drama.domain.ComicProductionStats
import com.huangguo.drama.domain.ProductionCostEstimate
import com.huangguo.drama.domain.model.ImageModelConfig
import com.huangguo.drama.domain.model.Episode
import com.huangguo.drama.domain.model.StoryboardShot
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.ProjectProducerDashboardAnalyzer
import com.huangguo.drama.domain.ProjectProducerDashboardReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

private suspend fun DramaRepository.comicStats(
    projectId: String,
    config: ImageModelConfig,
    episodeId: String? = null
) = withContext(Dispatchers.IO) {
    val library = comicBookStore.archiveChapters(projectId)
    val chapters = if (episodeId == null) library.filter { it.isPrimaryEdition } else {
        library.filter { it.id == episodeId }.ifEmpty {
            val number = observeEpisodes(projectId).first().firstOrNull { it.id == episodeId }?.episodeNumber
            library.filter { it.isPrimaryEdition && (it.parentChapterNumber ?: it.chapterNumber) == number }
        }
    }
    if (chapters.isEmpty()) return@withContext null
    val slots = ((appContext?.applicationContext as? EngineStorageHost) ?: EngineRuntimeBridge.storageHost)?.agentModelSlotStore
    slots?.awaitBootstrap()
    val vision = slots?.resolveProfileWithApiKey(AgentModelSlot.VISION)
        ?.takeIf { !it.first.requiresApiKey || it.second.isNotBlank() }
    val price = estimateImageCallCostCny(config)
    var ready = 0
    var failed = 0
    var candidates = 0
    var exported = 0
    var remaining = 0
    var cost = 0.0
    var calls = 0
    fun exists(path: String) = path.isNotBlank() && File(path.removePrefix("file://")).let { it.isFile && it.length() > 0 }
    for (chapter in chapters) {
        val pending = chapter.panels.filterNot { it.isProductionReady(chapter.enableQualityGate, vision != null) }
        ready += chapter.panels.size - pending.size
        failed += pending.count { it.status == ComicPanelStatus.FAILED || it.qualityStatus == ComicQualityStatus.VISION_FAILED }
        candidates += chapter.panels.sumOf { panel -> panel.candidates.count { exists(it.imagePath) } }
        val delivered = comicBookStore.currentPreviewPath(chapter) != null
        if (delivered) exported++
        if (!delivered || pending.isNotEmpty()) remaining++
        val estimate = ComicGenerationPipeline.estimateChapterRenderAndRepair(
            pending, price, chapter.enableQualityGate, vision?.first, vision?.second.orEmpty()
        )
        cost += estimate.costCny
        calls += estimate.imageCalls
    }
    ComicProductionStats(chapters.size, chapters.count { it.hasCompleteLayout() }, chapters.sumOf { it.panels.size },
        ready, failed, candidates, exported, remaining, calls, cost)
}

private suspend fun DramaRepository.estimateStoryboardCost(
    episodes: List<Episode>, shots: List<StoryboardShot>, default: ImageModelConfig
) = withContext(Dispatchers.IO) {
    val locked = getLockedShotIds()
    val ids = episodes.mapTo(hashSetOf()) { it.id }
    val configs = mutableMapOf<String, ImageModelConfig>()
    val overrides = mutableMapOf<String, ImageModelConfig>()
    for (shot in shots) {
        if (shot.episodeId !in ids || shot.id in locked || !ProductionCostEstimator.needsImage(shot)) continue
        val profile = readShotImageSettings(shot).profileId
        if (profile.isNotEmpty()) overrides[shot.id] = configs.getOrPut(profile) { configStore.imageConfigForShot(profile) }
    }
    ProductionCostEstimator.estimateBookRemainingCost(episodes, shots.groupBy { it.episodeId }, default, locked, overrides)
}

suspend fun DramaRepository.estimateRemainingProduction(projectId: String, episodeId: String? = null): ProductionCostEstimate =
    withContext(Dispatchers.IO) {
        val config = resolveImageConfigForProject(projectId)
        comicStats(projectId, config, episodeId)?.let {
            return@withContext ProductionCostEstimator.estimateComic(it, config)
        }
        val episodes = observeEpisodes(projectId).first().filter { episodeId == null || it.id == episodeId }
        estimateStoryboardCost(episodes, observeProjectShots(projectId).first(), config)
    }

suspend fun DramaRepository.buildProjectProducerDashboard(
    projectId: String
): ProjectProducerDashboardReport {
    val cleanProjectId = projectId.trim()
    require(cleanProjectId.isNotEmpty()) { "项目 ID 不能为空" }

    val project = observeProject(cleanProjectId).first()
        ?: error("项目不存在：$cleanProjectId")
    val episodes = observeEpisodes(cleanProjectId).first()
        .sortedBy { it.episodeNumber }
    val shots = observeProjectShots(cleanProjectId).first()
    val characters = observeCharacters(cleanProjectId).first()
    val scenes = observeScenes(cleanProjectId).first()

    val projectCosts = withContext(Dispatchers.IO) {
        val shotIds = shots.mapTo(hashSetOf()) { it.id }
        ActualCostLedgerAnalyzer.projectTotals(readBudgetEntries(strict = false), cleanProjectId) { it in shotIds }
    }

    val config = resolveImageConfigForProject(cleanProjectId)
    val comics = comicStats(cleanProjectId, config)
    val bookCostEstimate = try {
        if (comics != null) ProductionCostEstimator.estimateComic(comics, config)
        else estimateStoryboardCost(episodes, shots, config)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    val reviewNotesByEpisode = try {
        getShotReviewNotesForProject(cleanProjectId)
            .groupBy { it.episodeId }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptyMap()
    }

    return ProjectProducerDashboardAnalyzer.analyze(
        project = project,
        episodes = episodes,
        shots = shots,
        characters = characters,
        scenes = scenes,
        projectCosts = projectCosts,
        bookCostEstimate = bookCostEstimate,
        reviewNotesByEpisode = reviewNotesByEpisode,
        comics = comics
    )
}
