package com.huangguo.drama.data

import com.huangguo.drama.data.local.CostGovernanceConfig
import com.huangguo.drama.domain.ProductionCostEstimator
import com.huangguo.drama.domain.ProjectProducerDashboardAnalyzer
import com.huangguo.drama.domain.ProjectProducerDashboardReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * Wave-10 制片人项目总览仓库扩展。
 *
 * 通过组合 [DramaRepository] 已公开的响应式查询与成本/审片聚合接口，
 * 在不改动 `DramaRepository.kt` 的前提下生成 [ProjectProducerDashboardReport]。
 */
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

    val actualCostSummary = try {
        summarizeActualCostLedger()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    val bookCostEstimate = try {
        ProductionCostEstimator.estimateBookRemainingCost(
            episodes = episodes,
            shotsByEpisode = shots.groupBy { it.episodeId },
            imageConfig = imageConfigFlow.first(),
            lockedShotIds = getLockedShotIds()
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    val governanceConfig = try {
        costGovernanceConfigFlow.first()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        CostGovernanceConfig()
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
        actualCostSummary = actualCostSummary,
        bookCostEstimate = bookCostEstimate,
        governanceConfig = governanceConfig,
        reviewNotesByEpisode = reviewNotesByEpisode
    )
}
